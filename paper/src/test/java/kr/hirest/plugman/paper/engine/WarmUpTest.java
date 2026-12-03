package kr.hirest.plugman.paper.engine;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.clean.CleanRun;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.command.CommandEvents;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandPrecedence;
import kr.hirest.plugman.paper.command.CommandResend;
import kr.hirest.plugman.paper.command.CommandSurface;
import kr.hirest.plugman.paper.command.HelpSurface;
import kr.hirest.plugman.paper.command.HelpTopics;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.help.HelpTopic;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The warm-up: when it runs, what it runs, and that a target that nothing belongs to changes nothing. */
class WarmUpTest {
    private final List<String> log = new ArrayList<>();

    /** Turned by hand. */
    private final class Turn implements Tasks {
        final List<Runnable> main = new ArrayList<>();
        final List<Runnable> async = new ArrayList<>();
        final List<Runnable> later = new ArrayList<>();
        final List<Duration> delays = new ArrayList<>();
        boolean gone;

        @Override
        public void main(Runnable r) {
            if (gone) throw new IllegalStateException("disabled");
            main.add(r);
        }

        @Override
        public void async(Runnable r) {
            if (gone) throw new IllegalStateException("disabled");
            async.add(r);
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            if (gone) throw new IllegalStateException("disabled");
            delays.add(d);
            later.add(r);
        }

        @Override
        public boolean onMain() {
            return true;
        }

        void tick() {
            run(main);
        }

        void run(List<Runnable> queue) {
            var now = List.copyOf(queue);
            queue.clear();
            now.forEach(Runnable::run);
        }
    }

    private final Turn turn = new Turn();
    private boolean idle = true;

    private WarmUp warmUp(WarmUp.Pass... passes) {
        return new WarmUp(turn, stop -> log.add("classes at " + Thread.currentThread().getPriority() + " " + stop.getAsBoolean()), List.of(passes), () -> idle, log::add);
    }

    private WarmUp.Pass pass(String name) {
        return new WarmUp.Pass(name, () -> log.add(name));
    }

    @Test
    void theClassesAreLoadedAtOnceAndThePassesOnePerTickLater() {
        warmUp(pass("a"), pass("b")).start();
        var priority = Thread.currentThread().getPriority();
        turn.run(turn.async);
        assertEquals(List.of("classes at " + Thread.MIN_PRIORITY + " false"), log);
        assertEquals(priority, Thread.currentThread().getPriority(), "the thread is not ours");
        assertEquals(List.of(WarmUp.DELAY), turn.delays);
        turn.tick();
        assertEquals(1, log.size());
        turn.run(turn.later);
        turn.tick();
        assertEquals("a", log.getLast());
        turn.tick();
        assertEquals("b", log.getLast());
        turn.tick();
        assertEquals(3, log.size());
        assertTrue(turn.main.isEmpty() && turn.later.isEmpty());
    }

    @Test
    void itWaitsForAnOperationAndGoesOnWhereItStopped() {
        warmUp(pass("a"), pass("b")).start();
        turn.run(turn.later);
        turn.tick();
        idle = false;
        turn.tick();
        turn.tick();
        assertEquals(List.of("a"), log);
        assertEquals(WarmUp.RETRY, turn.delays.getLast());
        turn.run(turn.later);
        turn.tick();
        assertEquals(List.of("a"), log);
        idle = true;
        turn.run(turn.later);
        turn.tick();
        assertEquals(List.of("a", "b"), log);
    }

    @Test
    void aPassThatFailsIsNotedAndTheOthersRun() {
        warmUp(new WarmUp.Pass("broken", () -> {
            throw new NoSuchMethodError("x");
        }), new WarmUp.Pass("worse", () -> {
            throw new IllegalStateException("y");
        }), pass("b")).start();
        turn.run(turn.later);
        for (var i = 0; i < 3; i++) turn.tick();
        assertEquals(List.of("Warm-up: broken: java.lang.NoSuchMethodError: x", "Warm-up: worse: java.lang.IllegalStateException: y", "b"), log);
    }

    @Test
    void afterTheEndNothingRunsAndNothingIsSaid() {
        var queued = warmUp(pass("a"));
        queued.start();
        turn.run(turn.later);
        queued.close();
        turn.tick();
        turn.run(turn.async);
        var waiting = warmUp(pass("a"));
        waiting.start();
        waiting.close();
        turn.run(turn.later);
        turn.run(turn.async);
        turn.tick();
        var never = warmUp(pass("a"));
        never.close();
        never.start();
        assertEquals(List.of(), log);
        assertTrue(turn.main.isEmpty() && turn.later.isEmpty() && turn.async.isEmpty());
    }

    @Test
    void aRefusedTaskIsTheEnd() {
        var one = warmUp(pass("a"), pass("b"));
        one.start();
        turn.run(turn.later);
        turn.gone = true;
        turn.tick();
        assertEquals("a", log.getFirst());
        turn.gone = false;
        one.start();
        assertTrue(turn.later.isEmpty());
    }

    // ---- classes ----

    @Test
    void theNamesOfTheClassesComeFromTheJarAndWhatCannotBeUsedIsSkipped(@TempDir Path folder) throws IOException {
        var jar = folder.resolve("a.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var name : List.of("a/B.class", "a/B$C.class", "META-INF/versions/9/a/B.class", "module-info.class", "a/package-info.class", "x.yml")) {
                zip.putNextEntry(new ZipEntry(name));
            }
        }
        assertEquals(List.of("a.B", "a.B$C"), ClassPreload.names(jar));
        var names = List.of(Initialised.class.getName(), "a.B", Broken.class.getName(), EmptyTarget.class.getName());
        assertEquals(new ClassPreload.Result(2, 2), ClassPreload.load(names, getClass().getClassLoader(), () -> false));
        assertEquals("yes", System.getProperty("warm-up-test.initialised"));
        assertEquals(new ClassPreload.Result(0, 0), ClassPreload.load(names, getClass().getClassLoader(), () -> true));
    }

    static final class Initialised {
        static {
            System.setProperty("warm-up-test.initialised", "yes");
        }
    }

    static final class Broken {
        static final int VALUE = fail();

        private static int fail() {
            throw new IllegalStateException("no");
        }
    }

    // ---- passes ----

    private final EngineRig rig = new EngineRig();
    private final List<LoadProgress> progress = new ArrayList<>();
    private final List<String> ran = new ArrayList<>();

    private final CleanSteps steps = new CleanSteps() {
        @Override
        public Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
            assertEquals(EmptyTarget.ID, id);
            if (mode == Mode.FAILED_LOAD) progress.add(failed);
            return new Work() {
                private List<CleanStep> made(List<String> names) {
                    return names.stream().map(name -> (CleanStep) new CleanStep() {
                        @Override
                        public String name() {
                            return name;
                        }

                        @Override
                        public void run(CleanRun run) {
                            assertTrue(run.target().loaders().isEmpty() && run.target().plugin() == null);
                            ran.add(mode + " " + name);
                            rig.log.add("step " + name);
                            if (mode == Mode.FAILED_LOAD && name.equals("commands")) assertTrue(failed.commands() != null);
                        }
                    }).toList();
                }

                @Override
                public List<CleanStep> before() {
                    return made(CleanOrder.BEFORE);
                }

                @Override
                public List<CleanStep> after() {
                    return made(CleanOrder.after(mode));
                }

                @Override
                public List<WeakReference<ClassLoader>> closed() {
                    return List.of();
                }

                @Override
                public List<CleanStep> finish() {
                    return List.of();
                }

                @Override
                public boolean prunePending() {
                    return false;
                }

                @Override
                public boolean prune() {
                    return false;
                }

                @Override
                public int sweep() {
                    return 0;
                }
            };
        }

        @Override
        public List<Reason> left(TargetRef target, Mode mode) {
            ran.add(mode + " verify");
            return List.of();
        }
    };

    private List<WarmUp.Pass> passes(OperationCommands commands, LoadCommands load) {
        var finish = new OperationFinish(rig, commands, rig, reason -> "", EngineProblem::english, rig.problems::add, StepTrace.OFF);
        return EnginePasses.of(new EnginePasses.Parts(steps, rig.load, load, commands, finish, new LoaderFinder(loader -> null, List::of),
            with -> new Unloader(rig, with, rig.mark, reason -> "", EngineProblem::english, StepTrace.OFF), target -> ran.add("quiet"), List.of(pass("look")), reason -> ""));
    }

    private final OperationCommands counted = new OperationCommands() {
        @Override
        public void beginOperation() {
            rig.log.add("begin operation");
        }

        @Override
        public Gone unload(TargetRef target) {
            throw new AssertionError("only the live steps call it");
        }

        @Override
        public Gone prune(TargetRef target) {
            rig.log.add("prune");
            return Gone.NOTHING;
        }

        @Override
        public void settle() {
            rig.log.add("settle");
        }

        @Override
        public Resent resend() {
            throw new AssertionError("the players are sent nothing");
        }

        @Override
        public void endOperation() {
            rig.log.add("end operation");
        }
    };

    @Test
    void everyStepRunsOnceForAnUnloadAndForAFailedLoad() {
        rig.load.registered.put("other.use", new Permission("other.use"));
        for (var pass : passes(counted, rig.load)) pass.work().run();
        var expected = new HashSet<String>();
        for (var mode : List.of("UNLOAD", "FAILED_LOAD")) {
            for (var list : List.of(CleanOrder.BEFORE, CleanOrder.AFTER)) for (var name : list) expected.add(mode + " " + name);
            expected.remove(mode + " block-reload-flag");
            expected.add(mode + " verify");
        }
        expected.add("quiet");
        assertEquals(expected, new HashSet<>(ran));
        assertEquals(expected.size(), ran.size());
        assertEquals(List.of("look"), log);
        assertEquals(List.of(), rig.problems);
        assertEquals(1, rig.load.log.stream().filter(line -> line.startsWith("commands plugin false")).count(), "the event, for nobody");
        assertEquals(List.of(), rig.load.log.stream().filter(line -> !line.startsWith("commands")).toList(), "nothing of a load is done");
        assertEquals(1, rig.queued.size(), "what the end leaves for the next tick");
        rig.log.clear();
        rig.tick();
        assertEquals(List.of("release-scheduler"), rig.log);
        assertFalse(rig.state.active());
    }

    @Test
    void whatIsOfTheCommandsHasAnOperationOfItsOwnAlsoWhenItFails() {
        for (var pass : passes(counted, rig.load)) if (pass.name().endsWith(" commands")) pass.work().run();
        assertEquals(List.of("begin operation", "step commands", "end operation", "begin operation", "step commands", "end operation",
            "begin operation", "prune", "settle", "end operation"), rig.log);
        rig.log.clear();
        rig.load.failAt = "commands apply";
        for (var pass : passes(counted, rig.load)) {
            if (!pass.name().equals("load commands")) continue;
            try {
                pass.work().run();
            } catch (RuntimeException expected) {
                rig.log.add("failed");
            }
        }
        assertEquals(List.of("begin operation", "end operation", "failed"), rig.log);
    }

    /** A permission that another plugin registers between two passes must not look like one of the load. */
    @Test
    void aFailedLoadSeesNothingNewInAnyPass() {
        var i = 0;
        for (var pass : passes(counted, rig.load)) {
            var name = "other." + i++;
            rig.load.registered.put(name, new Permission(name));
            rig.load.recipes.add(name);
            rig.load.enabledOthers.add(FakePlugins.plugin(name));
            progress.clear();
            pass.work().run();
            for (var one : progress) {
                assertEquals(List.of(), one.newPermissions(rig.load.permissions()), pass.name());
                assertEquals(List.of(), one.newRecipes(rig.load.recipes()), pass.name());
                assertFalse(one.othersEnabled(rig.load.enabledPlugins()), pass.name());
                assertFalse(one.recipesReplaced(rig.load.recipeTable(), rig.load.recipes()), pass.name());
                assertFalse(one.touched());
            }
        }
    }

    // ---- the real command package ----

    private final CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
    private final Map<String, HelpTopic> topics = new TreeMap<>();

    private CommandNode<CommandSourceStack> put(String label) {
        var node = LiteralArgumentBuilder.<CommandSourceStack>literal(label).executes(c -> 1)
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("sub").executes(c -> 1)).build();
        dispatcher.getRoot().addChild(node);
        return node;
    }

    private List<Object> tree() {
        var out = new ArrayList<>();
        for (var node : dispatcher.getRoot().getChildren()) {
            out.add(List.of(node.getName(), System.identityHashCode(node), System.identityHashCode(node.getCommand()), node.getChildren().size()));
        }
        return out;
    }

    @Test
    void theRealCommandsAndHelpTopicsStay() {
        var surface = (CommandSurface) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CommandSurface.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "root" -> dispatcher.getRoot();
                case "dispatcher", "mirroredDispatcher" -> dispatcher;
                case "plugins" -> List.of();
                case "commandAliases" -> Map.of("missing", new String[]{"gone x"}, "tpx", new String[]{"tp x"});
                case "knownCommands", "loaders" -> Map.of();
                case "commandBehind" -> null;
                case "buildsInFlight", "bootstrapOnly" -> false;
                default -> throw new AssertionError("changes the server: " + method);
            });
        var lock = new Object();
        var help = (HelpSurface) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{HelpSurface.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "topics" -> topics;
                case "factories" -> new HashMap<>();
                case "lock" -> lock;
                case "command" -> null;
                case "ignoredPlugins" -> java.util.Set.of();
                case "topicsOf" -> topics.values();
                case "amend" -> null;
                default -> throw new AssertionError("changes the server: " + method);
            });
        put("tp");
        put("minecraft:tp");
        put("other:do");
        var held = put("do");
        topics.put("/tp", new HelpTopic() {
            @Override
            public boolean canSee(org.bukkit.command.CommandSender sender) {
                return true;
            }
        });
        var ledger = new CommandLedger();
        ledger.recordYield("Yielder", "do", "Other");
        ledger.record(new CommandLedger.Displacement(FakePlugins.meta("Other"), "do", held, put("outside"), null, dispatcher));
        dispatcher.getRoot().removeCommand("outside");
        var before = List.of(tree(), Map.copyOf(topics), ledger.yields(), ledger.all());

        var registrar = (CommandEvents.Registrar) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{CommandEvents.Registrar.class}, (p, m, a) -> {
            if (m.getName().equals("fire")) assertEquals(null, a[0], "no handler belongs to nobody");
            return m.getName().equals("invalid") ? true : null;
        });
        var precedence = new CommandPrecedence(surface, ledger);
        var commands = new ServerCommands(surface, ledger, new HelpTopics(help), new CommandResend(rig), List::of, precedence::settle);
        var load = new ServerLoadCommands(surface, ledger, registrar, new HelpTopics(help), reason -> {
            throw new AssertionError(reason.toString());
        });
        for (var pass : passes(commands, load)) if (pass.name().endsWith(" commands")) pass.work().run();
        var target = EmptyTarget.make();
        commands.beginOperation();
        assertEquals(OperationCommands.Gone.NOTHING, commands.unload(target));
        var session = load.begin(EmptyTarget.ID, (StepRecorder) rig);
        assertEquals(OperationCommands.Gone.NOTHING, session.abandon(target));
        commands.endOperation();
        assertEquals(before, List.of(tree(), Map.copyOf(topics), ledger.yields(), ledger.all()));
        assertEquals(List.of(), ledger.snapshots());
    }
}
