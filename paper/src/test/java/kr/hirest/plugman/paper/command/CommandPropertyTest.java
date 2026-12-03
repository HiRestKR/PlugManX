package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.PaperBrigadier;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import kr.hirest.plugman.core.model.Reason;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Random sequences of loads, unloads, reloads, failed loads, bundles and data reloads over plugins that register
 * Bukkit, Brigadier API and raw commands, redirects and merges, next to vanilla commands. After every operation:
 * (1) every node that a plugin outside the operation made is the same object with the same command, requirement and
 * children, (2) no label of a live plugin outside the operation changed owner, (3) nothing in the tree refers to code
 * of an unloaded plugin, (4) a reload leaves the label map as it was, (5) when everything is unloaded the tree is the
 * server's own again. Who made a node is known from the generator (the nodes that appeared while a plugin registered),
 * never from the code under test.
 */
class CommandPropertyTest {
    private static final int SEEDS = 200;
    private static final String[] LABELS = {"a", "b", "c", "d"};
    private static final String[] VANILLA = {"va", "vb", "vc"};
    private static final String SERVER = "vanilla";

    private enum Kind { BUKKIT, API, RAW, GUARDED, REDIRECT, MERGE_CHILD, MERGE_COMMAND, GUARDED_CHILD, GRANDCHILD, API_REDIRECT }

    private record Reg(Kind kind, String label, String extra) {
    }

    private record State(Object command, Object requirement, List<CommandNode<CommandSourceStack>> children) {
    }

    /** One seed: a server, its plugins and what the generator knows about them. */
    private static final class World {
        final Sim sim = new Sim();
        final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
        final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);
        final Random random;
        final Map<String, List<Reg>> specs = new LinkedHashMap<>();
        final Map<String, Sim.Sp> loaded = new LinkedHashMap<>();
        final Map<CommandNode<?>, String> makers = new IdentityHashMap<>();
        final List<String> log = new ArrayList<>();
        final Set<Object> reported = new HashSet<>();
        /** Labels that were reported once as redirecting into a node that is gone: the field is final, they stay so. */
        final Set<Object> dangling = new HashSet<>();
        /** Plugins whose raw registrations a data reload dropped: their next reload brings those back, which adds labels. */
        final Set<String> stale = new HashSet<>();
        Map<String, String> initialLabels;
        /** The vanilla roots by identity, as long as nothing replaced them for good: a data reload or a plugin from the start does. */
        Map<String, CommandNode<CommandSourceStack>> initialRoots;

        World(long seed) {
            random = new Random(seed);
            vanilla();
            sim.aliases.put("ya", new String[]{"a"});
            sim.aliases.put("yb", new String[]{"p1:b"});
            claim(SERVER);
            initialLabels = labels();
            initialRoots = sim.ids();
            for (int p = 0; p < 4; p++) specs.put("P" + p, spec(p));
        }

        void vanilla() {
            for (var label : VANILLA) {
                var builder = LiteralArgumentBuilder.<CommandSourceStack>literal(label).requires(new Sim.ServerCheck()).executes(c -> 1);
                if (!label.equals("va")) builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal("deep").executes(c -> 1));
                var node = builder.build();
                var root = sim.nms.getRoot();
                if (root.getChild(label) == null) root.addChild(node);
                root.removeCommand("minecraft:" + label);
                root.addChild(PaperBrigadier.copyLiteral("minecraft:" + label, node));
            }
        }

        List<Reg> spec(int index) {
            var out = new ArrayList<Reg>();
            int count = 2 + random.nextInt(4);
            String ownRaw = null;
            for (int i = 0; i < count; i++) {
                var kind = Kind.values()[random.nextInt(Kind.values().length)];
                var label = random.nextInt(5) == 0 ? VANILLA[random.nextInt(VANILLA.length)] : LABELS[random.nextInt(LABELS.length)];
                switch (kind) {
                    case BUKKIT, API -> out.add(new Reg(kind, label, random.nextBoolean() ? LABELS[random.nextInt(LABELS.length)] : null));
                    case RAW -> {
                        out.add(new Reg(kind, label, null));
                        ownRaw = "p" + index + ":" + label;
                    }
                    case GUARDED -> out.add(new Reg(kind, "g" + index + label, null));
                    case REDIRECT -> {
                        if (ownRaw != null) out.add(new Reg(kind, "r" + index + i, ownRaw));
                    }
                    case MERGE_CHILD -> out.add(new Reg(kind, random.nextBoolean() ? VANILLA[random.nextInt(VANILLA.length)] : label, "k" + index));
                    case MERGE_COMMAND -> out.add(new Reg(kind, random.nextBoolean() ? VANILLA[random.nextInt(VANILLA.length)] : label, null));
                    case GUARDED_CHILD -> out.add(new Reg(kind, label, "q" + index));
                    case GRANDCHILD -> out.add(new Reg(kind, label, "q" + random.nextInt(4)));
                    case API_REDIRECT -> out.add(new Reg(kind, "x" + index + i, LABELS[random.nextInt(LABELS.length)]));
                }
            }
            return out;
        }

        /** Plays the registrations of a plugin; {@code apiOnly} is what the server's refire after a data reload reaches. */
        void register(Sim.Sp sp, int upTo, boolean apiOnly) {
            var spec = specs.get(sp.name);
            for (int i = 0; i < Math.min(upTo, spec.size()); i++) {
                var reg = spec.get(i);
                if (apiOnly && reg.kind() != Kind.API && reg.kind() != Kind.API_REDIRECT) continue;
                String[] aliases = reg.extra() == null ? new String[0] : new String[]{reg.extra()};
                switch (reg.kind()) {
                    case BUKKIT -> sp.bukkit(reg.label(), aliases);
                    case API -> sp.api(reg.label(), aliases);
                    case RAW -> sp.raw(reg.label());
                    case GUARDED -> sp.rawGuarded(reg.label());
                    case REDIRECT -> {
                        if (sim.at(reg.extra()) != null) sp.rawRedirect(reg.label(), sim.at(reg.extra()));
                    }
                    case MERGE_CHILD -> {
                        if (sim.at(reg.label()) != null) sp.mergeChild(reg.label(), reg.extra());
                    }
                    case MERGE_COMMAND -> sp.mergeCommand(reg.label());
                    case GUARDED_CHILD -> {
                        if (sim.at(reg.label()) != null) sp.mergeGuardedChild(reg.label(), reg.extra());
                    }
                    case GRANDCHILD -> {
                        var top = sim.at(reg.label());
                        if (top != null && top.getChild(reg.extra()) != null) sp.mergeGrandchild(reg.label(), reg.extra(), "z" + sp.name);
                    }
                    case API_REDIRECT -> {
                        if (sim.at(reg.extra()) != null) sp.apiRedirect(reg.label(), reg.extra());
                    }
                }
            }
            claim(sp.name);
        }

        /** Every node that is in the tree now and was not known belongs to {@code maker}; null stands for the engine. */
        void claim(String maker) {
            for (var node : states().keySet()) if (!makers.containsKey(node)) makers.put(node, maker);
        }

        Map<CommandNode<CommandSourceStack>, State> states() {
            var out = new IdentityHashMap<CommandNode<CommandSourceStack>, State>();
            collect(sim.nms.getRoot().getChildren(), out);
            return out;
        }

        private void collect(Collection<CommandNode<CommandSourceStack>> nodes, Map<CommandNode<CommandSourceStack>, State> out) {
            for (var node : nodes) {
                if (out.containsKey(node)) continue;
                out.put(node, new State(node.getCommand(), node.getRequirement(), List.copyOf(node.getChildren())));
                collect(node.getChildren(), out);
            }
        }

        Map<String, String> labels() {
            var out = new TreeMap<String, String>();
            for (var child : sim.nms.getRoot().getChildren()) out.put(child.getName(), sim.who(child.getName()));
            return out;
        }

        void note(Collection<Reason> residues) {
            for (var residue : residues) {
                reported.add(residue.args().getFirst());
                if (residue.key() == kr.hirest.plugman.core.model.MessageKey.RESIDUE_COMMAND_REDIRECT) dangling.add(residue.args().getFirst());
            }
        }

        Sim.Sp load(String name, int upTo) {
            var marks = precedence.begin(name);
            var sp = sim.plugin(name);
            register(sp, upTo, false);
            note(precedence.apply(marks, sp).residues());
            loaded.put(name, sp);
            stale.remove(name);
            claim(null);
            return sp;
        }

        void failedLoad(String name, int upTo) {
            var marks = precedence.begin(name);
            var sp = sim.plugin(name);
            register(sp, upTo, false);
            var result = cleaner.abandonLoad(sp, marks);
            note(result.residues());
            result.close();
            sim.unlist(sp);
            claim(null);
        }

        void unload(String name) {
            var sp = loaded.remove(name);
            var result = cleaner.unload(sp);
            note(result.residues());
            result.close();
            sim.unlist(sp);
            claim(null);
        }

        void finish() {
            precedence.settle();
            sim.ledger.endOperation();
            sim.ledger.beginOperation();
            claim(null);
        }

        /** The server's data reload: a new tree with the vanilla commands, the Bukkit nodes moved over, COMMANDS fired again in handler order. */
        void dataReload() {
            sim.replaceDispatcher();
            initialRoots = null;
            stale.addAll(loaded.keySet());
            vanilla();
            claim(SERVER);
            for (var sp : loaded.values()) register(sp, Integer.MAX_VALUE, true);
            precedence.afterDataReload();
            claim(null);
        }

        boolean ownedBy(Object code, Collection<String> names, boolean unloadedOnly) {
            if (code == null) return false;
            Object inner = code instanceof BukkitCommandNode.BukkitBrigCommand ? sim.commandBehind(code) : code;
            for (var sp : sim.sims) {
                if (names != null && !names.contains(sp.name)) continue;
                if (unloadedOnly && sim.plugins.contains(sp.plugin)) continue;
                if (sp.classOwned(code) || (inner != null && sp.classOwned(inner))) return true;
                if (inner instanceof org.bukkit.command.PluginIdentifiableCommand named && named.getPlugin() == sp.plugin) return true;
            }
            return false;
        }
    }

    @Test
    @Timeout(60)
    void randomSequencesNeverTouchOtherPluginsAndAlwaysComeBackToTheServersTree() {
        long start = System.nanoTime();
        var failures = new ArrayList<String>();
        for (long seed = 1; seed <= SEEDS; seed++) {
            try {
                run(seed);
            } catch (AssertionError e) {
                failures.add(e.getMessage());
            }
        }
        System.out.printf("property: %d seeds in %d ms, %d failed%n", SEEDS, (System.nanoTime() - start) / 1_000_000, failures.size());
        if (!failures.isEmpty()) fail(failures.size() + " of " + SEEDS + " seeds failed; the first ones:\n" + String.join("\n\n", failures.subList(0, Math.min(4, failures.size()))));
    }

    private void run(long seed) {
        var world = new World(seed);
        var random = world.random;
        try {
            // some plugins are there from the server start: registered in order, without the engine
            if (random.nextBoolean()) {
                var sp = world.sim.plugin("P0");
                world.register(sp, Integer.MAX_VALUE, false);
                world.loaded.put("P0", sp);
                world.initialRoots = null;
                world.log.add("start P0");
                // the server registers the commands.yml aliases after all plugins, when their targets exist
                world.sim.aliases.forEach((alias, lines) -> {
                    if (world.sim.at(lines[0]) != null && world.sim.at(alias) == null) world.sim.alias(alias, lines[0]);
                });
                world.claim(SERVER);
                // such an alias stays when its target goes, as on a server without the engine
                world.labels().forEach((label, owner) -> {
                    if (owner.equals("alias")) world.initialLabels.put(label, owner);
                });
            }
            int steps = 4 + random.nextInt(6);
            for (int step = 0; step < steps; step++) step(world, random);
            for (var name : List.copyOf(world.loaded.keySet())) operation(world, "unload " + name, Set.of(name), false, () -> world.unload(name));
            checkServersOwn(world);
        } catch (AssertionError | RuntimeException e) {
            var text = new StringBuilder("seed " + seed + ": " + e + "\nspecs: " + world.specs + "\noperations:");
            for (var line : world.log) text.append("\n  ").append(line);
            text.append("\nlabels: ").append(world.labels());
            throw new AssertionError(text.toString(), e);
        }
    }

    private void step(World world, Random random) {
        var names = new ArrayList<>(world.specs.keySet());
        var name = names.get(random.nextInt(names.size()));
        boolean up = world.loaded.containsKey(name);
        int size = world.specs.get(name).size();
        switch (random.nextInt(8)) {
            case 0, 1 -> {
                if (up) operation(world, "unload " + name, Set.of(name), false, () -> world.unload(name));
                else operation(world, "load " + name, Set.of(name), false, () -> world.load(name, size));
            }
            case 2, 3 -> {
                if (up) operation(world, "reload " + name, Set.of(name), true, () -> {
                    world.unload(name);
                    world.load(name, size);
                });
                else operation(world, "load " + name, Set.of(name), false, () -> world.load(name, size));
            }
            case 4 -> {
                int upTo = random.nextInt(size + 1);
                if (up) operation(world, "failed reload " + name + " at " + upTo + ", rollback", Set.of(name), true, () -> {
                    world.unload(name);
                    world.failedLoad(name, upTo);
                    world.load(name, size);
                });
                else operation(world, "failed load " + name + " at " + upTo, Set.of(name), false, () -> world.failedLoad(name, upTo));
            }
            case 5, 6 -> {
                var other = names.get(random.nextInt(names.size()));
                if (other.equals(name) || !up || !world.loaded.containsKey(other)) return;
                boolean swap = random.nextBoolean();
                operation(world, "bundle " + name + " + " + other + (swap ? ", the second one up first" : ""), Set.of(name, other), true, () -> {
                    world.unload(other);
                    world.unload(name);
                    world.load(swap ? other : name, Integer.MAX_VALUE);
                    world.load(swap ? name : other, Integer.MAX_VALUE);
                });
            }
            default -> dataReload(world);
        }
    }

    private void operation(World world, String what, Set<String> members, boolean reload, Runnable body) {
        world.log.add(what);
        world.reported.clear();
        var before = world.states();
        var rootsBefore = world.sim.ids();
        var labelsBefore = world.labels();
        var liveBefore = Set.copyOf(world.loaded.keySet());
        boolean strict = reload && members.stream().noneMatch(world.stale::contains);
        body.run();
        world.finish();
        var now = world.states();
        var labelsNow = world.labels();
        checkOthersUntouched(world, members, before, rootsBefore, now, labelsNow);
        // (2) and (4)
        labelsBefore.forEach((label, owner) -> {
            // a member's API redirect is registered only while its target label exists, which the order of an operation changes
            if (members.contains(owner) && redirectLabel(label)) return;
            boolean ownerOutside = liveBefore.contains(owner) && !members.contains(owner);
            boolean ownNode = members.contains(owner) && owner.equals(world.makers.get(rootsBefore.get(label)));
            if (ownerOutside || (reload && ownNode) || (strict && !members.contains(owner))) {
                if (!owner.equals(labelsNow.get(label))) fail("label " + label + " was " + owner + "'s and is " + labelsNow.get(label) + "'s");
            }
        });
        if (strict) {
            for (var label : labelsNow.keySet()) {
                if (!labelsBefore.containsKey(label) && !redirectLabel(label)) fail("the reload added the label " + label);
            }
        }
        checkNoUnloadedCode(world, now);
    }

    private static boolean redirectLabel(String label) {
        return label.substring(label.indexOf(':') + 1).startsWith("x");
    }

    /** (1) */
    private void checkOthersUntouched(World world, Set<String> members, Map<CommandNode<CommandSourceStack>, State> before,
                                      Map<String, CommandNode<CommandSourceStack>> rootsBefore,
                                      Map<CommandNode<CommandSourceStack>, State> now, Map<String, String> labelsNow) {
        // a vanilla label is overridden as at server start: its node leaves with everything that is only below it,
        // also a child that another plugin had merged into it, and comes back when the plugin is unloaded
        var displaced = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
        for (var label : VANILLA) {
            var root = rootsBefore.get(label);
            if (root == null || !SERVER.equals(world.makers.get(root)) || now.containsKey(root) || SERVER.equals(labelsNow.get(label))) continue;
            var queue = new ArrayList<CommandNode<CommandSourceStack>>(List.of(root));
            while (!queue.isEmpty()) {
                var next = queue.removeLast();
                if (displaced.add(next) && before.containsKey(next)) queue.addAll(before.get(next).children());
            }
        }
        for (var entry : before.entrySet()) {
            var node = entry.getKey();
            var maker = world.makers.get(node);
            // what an unloaded plugin left behind is nobody's: it may go when the last command below it goes
            if (maker == null || members.contains(maker) || !(maker.equals(SERVER) || world.loaded.containsKey(maker))) continue;
            boolean server = maker.equals(SERVER);
            var after = now.get(node);
            if (after == null) {
                if (displaced.contains(node)) continue;
                // two nodes of one name under one label become one when Brigadier merges them: the command is what counts
                var command = entry.getValue().command();
                boolean merged = command != null && now.keySet().stream().anyMatch(n -> n.getName().equals(node.getName()) && n.getCommand() == command);
                if (merged) continue;
                fail("the node " + node.getName() + " of " + maker + " left the tree");
            }
            var was = entry.getValue();
            if (after.command() != was.command()) {
                boolean wasMembers = world.ownedBy(was.command(), members, false);
                boolean overridden = server && world.sim.at(node.getName()) == node && world.ownedBy(after.command(), members, false);
                if (!wasMembers && !overridden) fail("the command of " + node.getName() + " of " + maker + " changed");
                if (wasMembers && !overridden && world.ownedBy(after.command(), null, false) && !world.ownedBy(after.command(), Set.of(maker), false)
                    && !world.ownedBy(after.command(), members, false)) {
                    fail("the node " + node.getName() + " of " + maker + " got a command of a third plugin");
                }
            }
            if (after.requirement() != was.requirement()) fail("the requirement of " + node.getName() + " of " + maker + " changed");
            for (var child : was.children()) {
                var childMaker = world.makers.get(child);
                if (childMaker == null || members.contains(childMaker)) continue;
                if (!after.children().contains(child)) fail("the node " + node.getName() + " of " + maker + " lost its child " + child.getName());
            }
        }
    }

    /** (3) */
    private void checkNoUnloadedCode(World world, Map<CommandNode<CommandSourceStack>, State> now) {
        for (var node : now.keySet()) {
            if (world.reported.contains(node.getName())) continue;
            CommandNode<?> wrapped = node.wrappedCached;
            Object bukkit = wrapped instanceof BukkitCommandNode behind ? behind.getBukkitCommand() : null;
            for (var code : new Object[]{node.getCommand(), node.getRequirement(), node.getRedirectModifier(), bukkit}) {
                if (world.ownedBy(code, null, true)) fail("the node " + node.getName() + " holds code of an unloaded plugin: " + code);
            }
            if (wrapped != null && wrapped.apiCommandMeta != null && wrapped.apiCommandMeta.pluginMeta() != null) {
                var meta = wrapped.apiCommandMeta.pluginMeta();
                for (var sp : world.sim.sims) {
                    if (sp.meta == meta && !world.sim.plugins.contains(sp.plugin)) fail("the node " + node.getName() + " has the meta of an unloaded plugin");
                }
            }
            var redirect = node.getRedirect();
            if (redirect != null && !now.containsKey(redirect) && !world.dangling.contains(node.getName())
                && (world.ownedBy(redirect.getCommand(), null, true) || world.ownedBy(redirect.getRequirement(), null, true))) {
                fail("the node " + node.getName() + " redirects into a node of an unloaded plugin");
            }
        }
    }

    private void dataReload(World world) {
        world.log.add("data reload");
        world.reported.clear();
        var labelsBefore = world.labels();
        world.dataReload();
        var labelsNow = world.labels();
        // rule 11 survives: a live plugin that held a label and still has a command for it keeps it against other plugins
        labelsBefore.forEach((label, owner) -> {
            var holder = world.loaded.get(owner);
            var after = labelsNow.get(label);
            if (holder == null || label.indexOf(':') >= 0 || owner.equals(after) || !world.loaded.containsKey(after)) return;
            if (world.sim.who(holder.meta.namespace() + ":" + label).equals(owner)) fail("after the data reload " + label + " went from " + owner + " to " + after);
        });
        checkNoUnloadedCode(world, world.states());
    }

    /** (5) */
    private void checkServersOwn(World world) {
        var labels = world.labels();
        if (!labels.equals(world.initialLabels)) fail("the tree is not the server's own again: " + labels + " instead of " + world.initialLabels);
        var now = world.states();
        if (world.initialRoots != null) {
            world.initialRoots.forEach((label, node) -> {
                if (world.sim.at(label) != node) fail("the server's node at " + label + " is not the same object as at the start");
            });
        }
        for (var entry : now.entrySet()) {
            var node = entry.getKey();
            if (world.ownedBy(node.getCommand(), null, false) || world.ownedBy(node.getRequirement(), null, false)) {
                fail("the node " + node.getName() + " still holds plugin code");
            }
            if (!SERVER.equals(world.makers.get(node)) && node.getName().startsWith("minecraft:")) fail("the twin " + node.getName() + " is not the server's node");
        }
        for (var label : VANILLA) {
            var root = world.sim.at(label);
            var twin = world.sim.at("minecraft:" + label);
            if (root.getCommand() != twin.getCommand() || root.getRequirement() != twin.getRequirement()
                || !List.copyOf(root.getChildren()).equals(List.copyOf(twin.getChildren()))) {
                fail("the vanilla command " + label + " differs from its twin");
            }
            for (var child : twin.getChildren()) if (!SERVER.equals(world.makers.get(child))) fail("the vanilla command " + label + " kept a child " + child.getName());
        }
    }
}
