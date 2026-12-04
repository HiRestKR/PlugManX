package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.PaperBrigadier;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * What each command step of a reload costs on a tree like a full server's: about 1500 roots and 12000 nodes. Not a test;
 * run {@link #main} with the test class path, an argument names one shape ({@code cold <shape> with|without} times the first
 * reload in a fresh JVM, with or without the pre-warm of the engine). Prints the first run and the median of warmed
 * runs of every step.
 */
public final class CommandBench {
    private static final int WARM_UP = 300;
    private static final int RUNS = 200;

    /** How the plugin that is reloaded registers. */
    private static final Map<String, Consumer<Sim.Sp>> SHAPES = new LinkedHashMap<>();

    static {
        SHAPES.put("small", p -> p.api("small", "sm"));
        SHAPES.put("WorldEdit", p -> {
            for (var i = 0; i < 200; i++) tree(p, "we" + i, 14, 1, i % 3 == 0 ? List.of("wea" + i) : List.of());
        });
        SHAPES.put("Multiverse", p -> {
            for (var i = 0; i < 3; i++) tree(p, "mv" + i, 20, 20, List.of("mva" + i));
        });
        SHAPES.put("GrimAC", p -> tree(p, "grim", 30, 4, List.of("grimac", "ac", "gac")));
        SHAPES.put("raw", p -> {
            for (var i = 0; i < 60; i++) p.raw("raw" + i);
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void tree(Sim.Sp plugin, String label, int children, int below, List<String> aliases) {
        var run = (com.mojang.brigadier.Command) plugin.code("executes");
        var root = LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal(label).executes(run);
        for (var c = 0; c < children; c++) {
            var child = LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("c" + c).executes(run);
            for (var d = 1; d < below; d++) {
                child.then(LiteralArgumentBuilder.<io.papermc.paper.command.brigadier.CommandSourceStack>literal("d" + d).executes(run));
            }
            root.then(child);
        }
        plugin.register(root.build(), aliases);
    }

    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);
    private final BegunCommands phases = new BegunCommands(sim, sim.ledger, precedence);
    private final HelpTopics help;
    private final BenchHelp map;
    private final Map<String, List<Long>> times = new LinkedHashMap<>();
    private long at;

    private CommandBench() {
        for (var i = 0; i < 130; i++) {
            var builder = LiteralArgumentBuilder.<CommandSourceStack>literal("v" + i).requires(new Sim.ServerCheck()).executes(c -> 1);
            for (var k = 0; k < 7; k++) {
                var child = LiteralArgumentBuilder.<CommandSourceStack>literal("c" + k).executes(c -> 1);
                for (var d = 0; d < 4; d++) child.then(LiteralArgumentBuilder.<CommandSourceStack>literal("d" + d).executes(c -> 1));
                builder.then(child);
            }
            var node = builder.build();
            sim.nms.getRoot().addChild(node);
            sim.nms.getRoot().addChild(PaperBrigadier.copyLiteral("minecraft:v" + i, node));
        }
        for (var p = 0; p < 40; p++) {
            var plugin = sim.plugin("P" + p);
            for (var k = 0; k < 9; k++) plugin.bukkit("b" + p + "x" + k);
            for (var k = 0; k < 4; k++) tree(plugin, "a" + p + "x" + k, 6, 4, List.of());
            for (var k = 0; k < 2; k++) plugin.raw("r" + p + "x" + k);
        }
        map = new BenchHelp(sim);
        help = new HelpTopics(map);
        var labels = new ArrayList<String>();
        for (var node : sim.root().getChildren()) labels.add(node.getName());
        help.restore(labels);
    }

    private static int count(CommandNode<?> node, Set<CommandNode<?>> seen) {
        if (!seen.add(node)) return 0;
        var sum = 1;
        for (var child : node.getChildren()) sum += count(child, seen);
        return sum;
    }

    private void start() {
        at = System.nanoTime();
    }

    private void step(String name) {
        var took = System.nanoTime() - at;
        times.computeIfAbsent(name, key -> new ArrayList<>()).add(took);
        start();
    }

    private Sim.Sp reload(Sim.Sp old, Consumer<Sim.Sp> shape) {
        sim.ledger.endOperation();
        sim.ledger.beginOperation();
        start();
        var result = cleaner.unload(old);
        step("unload: tree");
        help.remove(old, result);
        help.restore(result.restored());
        step("unload: help");
        result.close();
        sim.unlist(old);
        sim.sims.remove(old);
        start();
        var taken = precedence.begin(old.name);
        step("load: marks");
        var plugin = sim.plugin(old.name);
        start();
        var begun = phases.pause(taken, plugin);
        step("staged: pause");
        var marks = phases.resume(begun, plugin).marks();
        step("staged: resume");
        new CommandEvents(sim, sim.ledger, new CommandEvents.Registrar() {
            @Override
            public boolean invalid() {
                return true;
            }

            @Override
            public void setValid() {
            }

            @Override
            public void invalidate() {
            }

            @Override
            public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> type) {
                step("load: fire before");
                shape.accept(plugin);
                start();
            }
        }).fire(plugin.plugin, Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, plugin);
        step("load: fire after");
        precedence.apply(marks, plugin);
        step("load: precedence");
        var labels = cleaner.namedLabels(plugin);
        step("load: named labels");
        help.add(plugin, labels);
        step("load: help");
        precedence.settle();
        step("finish: settle");
        return plugin;
    }

    /**
     * What the warm-up does about commands.
     *
     * @param look also the looks at slices of the tree, at the help of labels and the copy of the root
     */
    private void warm(int rounds, boolean look) {
        var looks = new CommandLook(sim);
        var longest = 0L;
        for (var round = 0; round < rounds; round++) {
            for (var mode = 0; mode < 2; mode++) {
                sim.ledger.beginOperation();
                var result = mode == 0 ? cleaner.unload(nobody()) : cleaner.abandonLoad(nobody(), precedence.begin("*warm-up*"));
                help.remove(nobody(), result);
                help.restore(result.restored());
                result.close();
                sim.ledger.endOperation();
            }
            sim.ledger.beginOperation();
            var target = nobody();
            var marks = phases.resume(phases.pause(precedence.begin("*warm-up*"), target), target).marks();
            precedence.apply(marks, target);
            help.add(target, cleaner.namedLabels(target));
            cleaner.pruneChildren(target).close();
            precedence.settle();
            sim.ledger.endOperation();
            CommandRehearsal.run(target.meta());
            HelpRehearsal.run(target.meta());
            for (var step = 0; step < (look ? 2 : 0); step++) {
                var begin = System.nanoTime();
                switch (step) {
                    case 0 -> looks.owners();
                    default -> looks.copyRoot();
                }
                longest = Math.max(longest, System.nanoTime() - begin);
                if (round == 0) System.out.printf("   longest (first round) %d: %.1f ms%n", step, (System.nanoTime() - begin) / 1e6);
            }
        }
        if (look) System.out.printf("   longest look %.1f ms%n", longest / 1e6);
    }

    private CommandTarget nobody() {
        var meta = new org.bukkit.plugin.PluginDescriptionFile("Nobody", "1", "x.Main");
        var none = NodeOwner.nobody();
        return (CommandTarget) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CommandTarget.class},
            (proxy, method, args) -> method.getName().equals("meta") ? meta : method.invoke(none, args));
    }

    /** The first reload after a warm-up of so many rounds. */
    private static void first(String shape, int rounds, boolean look) {
        var bench = new CommandBench();
        var running = bench.sim.plugin("Target");
        SHAPES.get(shape).accept(running);
        bench.warm(rounds, look);
        bench.reload(running, SHAPES.get(shape));
        bench.times.forEach((step, list) -> System.out.printf("   %-22s first %8.3f   median %7.3f%n", step, list.getFirst() / 1e6, 0.0));
    }

    /** The parts of a reload that the pre-warm is meant to make cheap, in the names of {@link #step}. */
    private static final List<String> PARTS = List.of("unload: tree", "load: marks", "staged: pause", "staged: resume", "load: precedence", "finish: settle");

    /**
     * A fresh JVM is cold, as a server is after the JVM dropped the compiled code: the first reload of the target is
     * timed after nothing but, when asked, the pre-warm of the engine (on a thread of its own, then the wait for the
     * compiler), and the reloads that follow give the warm medians. Prints one {@code RESULT} line per step.
     */
    /**
     * A server has loaded and initialised its classes long before the JVM drops compiled code: the classes of an earlier
     * run, named one per line in the file of the property {@code bench.classes}, are loaded first, so that a first run
     * measures cold code and not class loading.
     */
    private static void preload() {
        var file = System.getProperty("bench.classes");
        if (file == null) return;
        var loaded = 0;
        try {
            for (var name : java.nio.file.Files.readAllLines(java.nio.file.Path.of(file))) {
                try {
                    Class.forName(name, true, CommandBench.class.getClassLoader());
                    loaded++;
                } catch (ReflectiveOperationException | LinkageError skipped) {
                    // a class that this JVM cannot initialise in this order is simply loaded when it is used
                }
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        System.out.println("   classes loaded before the run: " + loaded);
    }

    /** How long each round of the pre-warm takes in a fresh JVM, the first with the making of the filler. */
    private static void rounds(int count) {
        preload();
        var prewarm = new CommandPrewarm();
        var meta = kr.hirest.plugman.paper.engine.EmptyTarget.make().meta();
        var sum = 0.0;
        for (var i = 0; i < count; i++) {
            var begin = System.nanoTime();
            prewarm.run(meta, 1, Long.MAX_VALUE, () -> false);
            var took = (System.nanoTime() - begin) / 1e6;
            sum += took;
            System.out.printf("   round %2d: %7.1f ms  (sum %7.1f)%n", i, took, sum);
        }
    }

    private static void cold(String shape, String how) throws InterruptedException {
        preload();
        var bench = new CommandBench();
        var running = bench.sim.plugin("Target");
        SHAPES.get(shape).accept(running);
        if (!how.equals("without")) {
            var begin = System.nanoTime();
            // "long" asks what ten times the budget of the engine would give
            Runnable work = how.equals("long") ? () -> System.out.println("   rounds: " + new CommandPrewarm().run(kr.hirest.plugman.paper.engine.EmptyTarget.make().meta(), 200, 4_000_000_000L, () -> false))
                : () -> kr.hirest.plugman.paper.engine.ReloadWarm.live(line -> System.out.println("   " + line)).beforeMain();
            var thread = new Thread(work, "pre-warm");
            thread.start();
            thread.join();
            System.out.printf("   pre-warm and wait: %.1f ms%n", (System.nanoTime() - begin) / 1e6);
        }
        for (var i = 0; i < WARM_UP + RUNS; i++) running = bench.reload(running, SHAPES.get(shape));
        var first = 0.0;
        var warm = 0.0;
        for (var entry : bench.times.entrySet()) {
            var list = entry.getValue();
            var steady = list.subList(WARM_UP, list.size()).stream().mapToLong(Long::longValue).sorted().toArray();
            var one = list.getFirst() / 1e6;
            var median = steady[steady.length / 2] / 1e6;
            System.out.printf("RESULT %s %.3f %.3f%n", entry.getKey(), one, median);
            if (PARTS.contains(entry.getKey())) {
                first += one;
                warm += median;
            }
        }
        System.out.printf("RESULT parts %.3f %.3f%n", first, warm);
    }

    public static void main(String[] args) throws InterruptedException {
        if (args.length == 2 && args[0].equals("rounds")) {
            rounds(Integer.parseInt(args[1]));
            return;
        }
        if (args.length == 3 && args[0].equals("cold")) {
            cold(args[1], args[2]);
            return;
        }
        if (args.length > 1) {
            first(args[0], Integer.parseInt(args[1]), Boolean.parseBoolean(args[2]));
            return;
        }
        for (var shape : SHAPES.entrySet()) {
            if (args.length > 0 && !args[0].equals(shape.getKey())) continue;
            var bench = new CommandBench();
            var seen = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
            var nodes = 0;
            for (var root : bench.sim.root().getChildren()) nodes += count(root, seen);
            var running = bench.sim.plugin("Target");
            System.out.printf("== %s: %d roots, %d nodes before the plugin%n", shape.getKey(), bench.sim.root().getChildren().size(), nodes);
            shape.getValue().accept(running);
            for (var i = 0; i < WARM_UP + RUNS; i++) running = bench.reload(running, shape.getValue());
            bench.times.forEach((step, list) -> {
                var warm = list.subList(WARM_UP, list.size()).stream().mapToLong(Long::longValue).sorted().toArray();
                System.out.printf("   %-22s first %8.3f   median %7.3f%n", step, list.getFirst() / 1e6, warm[warm.length / 2] / 1e6);
            });
        }
    }
}
