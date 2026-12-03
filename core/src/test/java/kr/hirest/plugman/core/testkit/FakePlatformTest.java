package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FakePlatformTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);

    @TempDir
    Path root;
    private FakePlatform platform;
    private FakeEngine engine;
    private FakeTasks tasks;
    private final RecordedSteps steps = new RecordedSteps();

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        engine = platform.engine();
        tasks = platform.tasks();
    }

    private <T> T main(Callable<T> code) throws Exception {
        return tasks.callMain(code);
    }

    private PreparedJar prepare(Path jar) throws Exception {
        var future = engine.prepare(jar, PLAIN);
        tasks.runAsync();
        return future.get();
    }

    private void load(FakePlugin plugin) throws Exception {
        var jar = prepare(platform.install(plugin));
        main(() -> engine.load(jar, PLAIN, steps));
    }

    private void violation(String text, Callable<?> code) {
        assertThrows(AssertionError.class, () -> main(code::call));
        assertViolation(text);
    }

    private void hook(Runnable code) throws Exception {
        main(() -> {
            code.run();
            return null;
        });
    }

    private void before(PluginId... ids) throws Exception {
        hook(() -> platform.hooks().before(Op.RELOAD, List.of(ids), PLAIN));
    }

    private void finish() throws Exception {
        main(() -> engine.finishOperation(steps));
        platform.endOperation();
    }

    private void assertViolation(String text) {
        var found = platform.violations().found();
        assertTrue(found.stream().anyMatch(line -> line.contains(text)), found.toString());
        assertThrows(AssertionError.class, platform::assertClean);
    }

    private EngineException engineFailure(Callable<?> code) {
        return assertThrows(EngineException.class, () -> main(code::call));
    }

    private Result result() {
        return new Result(Op.RELOAD, true, Map.of(), List.of(), false, List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0,
            platform.clock().instant());
    }

    // ---- tasks and clock ----

    @Test
    void mainTasksRunInTheNextTickAndNeverInline() {
        var ran = new ArrayList<String>();
        tasks.main(() -> {
            ran.add("first " + tasks.onMain());
            tasks.main(() -> ran.add("second"));
        });
        assertEquals(List.of(), ran);
        tasks.tick();
        assertEquals(List.of("first true"), ran);
        tasks.tick();
        assertEquals(List.of("first true", "second"), ran);
        assertEquals(Duration.ofMillis(100).toNanos(), platform.clock().nanos());
        assertFalse(tasks.onMain());
    }

    @Test
    void asyncTasksAreOffMain() {
        var ran = new ArrayList<Boolean>();
        tasks.async(() -> {
            ran.add(tasks.onMain());
            tasks.async(() -> ran.add(tasks.onMain()));
        });
        tasks.runAsync();
        assertEquals(List.of(false, false), ran);
    }

    @Test
    void delayedTasksRunAtTheirTime() {
        var ran = new ArrayList<Long>();
        tasks.asyncLater(Duration.ofSeconds(30), () -> ran.add(platform.clock().nanos() / 1_000_000_000));
        tasks.asyncLater(Duration.ofSeconds(10), () -> {
            ran.add(platform.clock().nanos() / 1_000_000_000);
            tasks.asyncLater(Duration.ofSeconds(5), () -> ran.add(platform.clock().nanos() / 1_000_000_000));
        });
        tasks.runUntilIdle();
        assertEquals(List.of(), ran);
        tasks.advance(Duration.ofSeconds(20));
        assertEquals(List.of(10L, 15L), ran);
        tasks.advance(Duration.ofSeconds(10));
        assertEquals(List.of(10L, 15L, 30L), ran);
    }

    @Test
    void theOtherTasksRunWhenOneThrows() {
        var ran = new ArrayList<String>();
        tasks.main(() -> {
            throw new IllegalStateException("boom");
        });
        tasks.main(() -> ran.add("other"));
        assertThrows(IllegalStateException.class, tasks::tick);
        assertEquals(List.of("other"), ran);
        tasks.tick();
    }

    @Test
    void anotherThreadIsNeverMain() throws Exception {
        assertFalse(main(() -> CompletableFuture.supplyAsync(tasks::onMain).get()));
    }

    @Test
    void endlessTasksAreNoticed() {
        Runnable[] again = new Runnable[1];
        again[0] = () -> tasks.main(again[0]);
        tasks.main(again[0]);
        assertThrows(IllegalStateException.class, tasks::runUntilIdle);
    }

    // ---- jars ----

    @Test
    void jarsRoundTrip() throws Exception {
        var plugin = FakePlugin.of("Big Plugin").version("2.0").required("A", "B").optional("C").loadBefore("D")
            .provides("Old").commands("big", "b").authors("someone").classVersion(65)
            .finding(Feature.TAGS, Support.NEEDS_DATA, "com/x, Main: a=b").finding(Feature.RECIPES, Support.WORKS, "y");
        var first = platform.install(plugin);
        assertEquals(plugin, FakePlugin.read(first));
        var copy = plugin.write(root.resolve("copy.jar"));
        assertEquals(-1, Files.mismatch(first, copy));
        assertEquals(plugin.findings(), platform.inspector().inspect(first, Op.LOAD, Optional.empty()));
        var found = platform.inspector().inspect(first, Op.LOAD, Optional.empty()).getFirst();
        assertEquals(platform.inspector().descriptor(first).id(), found.plugin());
        assertEquals("Big Plugin", platform.inspector().descriptor(first).id().name());
    }

    @Test
    void brokenJarsAreRefused() throws Exception {
        var file = Files.writeString(root.resolve("broken.jar"), "no zip");
        assertThrows(IOException.class, () -> platform.inspector().descriptor(file));
        var future = engine.prepare(file, PLAIN);
        tasks.runAsync();
        var failure = assertInstanceOf(EngineException.class, assertThrows(ExecutionException.class, future::get).getCause());
        assertEquals(Step.PREPARE, failure.step());
        assertEquals(Left.INTACT, failure.left());
        assertThrows(ExecutionException.class, () -> prepare(FakePlugin.of("New").classVersion(70).write(root.resolve("new.jar"))));
        platform.assertClean();
    }

    // ---- main-thread rules ----

    @Test
    void engineCallsOffMainAreViolations() throws Exception {
        platform.running(FakePlugin.of("A"));
        var jar = prepare(platform.install(FakePlugin.of("B")));
        List<org.junit.jupiter.api.function.Executable> calls = List.of(
            () -> engine.unload(A, steps), () -> engine.disable(A, steps), () -> engine.quiet(A),
            () -> engine.load(jar, PLAIN, steps), () -> engine.discard(jar), () -> engine.finishOperation(steps),
            () -> engine.dataReload(steps), platform::plugins, platform::selfCheck, platform::commandOwners, () -> platform.plugin(A),
            () -> platform.hooks().askUnload(A), () -> platform.hooks().before(Op.RELOAD, List.of(A), PLAIN),
            () -> platform.hooks().collectState(A, (key, value) -> {
            }), () -> platform.hooks().after(result()),
            () -> platform.leakProbe().cheap(new UnloadTicket(A, "1", root, List.of(), List.of(), List.of())));
        for (var call : calls) assertThrows(AssertionError.class, call);
        assertEquals(calls.size(), platform.violations().found().size());
        assertEquals(PluginState.ENABLED, platform.state("A"));
    }

    @Test
    void prepareAndInspectorOnMainAreViolations() throws Exception {
        var jar = platform.install(FakePlugin.of("A"));
        assertThrows(AssertionError.class, () -> main(() -> engine.prepare(jar, PLAIN)));
        assertThrows(AssertionError.class, () -> main(() -> platform.inspector().descriptor(jar)));
        assertThrows(AssertionError.class, () -> main(() -> platform.inspector().inspect(jar, Op.LOAD, Optional.empty())));
        assertViolation("engine.prepare was called on the main thread");
    }

    @Test
    void violationsThatCoreSwallowsAreRemembered() {
        try {
            engine.quiet(A);
        } catch (AssertionError ignored) {
            // what a broad catch in core would do
        }
        assertViolation("engine.quiet was called off the main thread");
    }

    // ---- life of plugins ----

    @Test
    void reloadReplacesThePlugin() throws Exception {
        platform.running(FakePlugin.of("A").commands("a"), FakePlugin.of("B"));
        var jar = prepare(platform.installUpdate(FakePlugin.of("A").version("2.0")));
        engine.cleans("A", new CleanCount("commands", 2));
        var ticket = main(() -> engine.unload(new PluginId("a"), steps));
        assertEquals(PluginState.NOT_LOADED, platform.state("A"));
        assertEquals(List.of(new CleanCount("commands", 2)), ticket.cleaned());
        assertEquals(1, ticket.loaders().size());
        assertEquals(Map.of(), main(platform::commandOwners));
        assertTrue(main(() -> engine.quiet(A)));
        var loaded = main(() -> engine.load(jar, PLAIN, steps));
        finish();
        assertEquals(jar.jar(), loaded.jar());
        assertEquals("2.0", platform.version("A"));
        assertEquals(List.of("B", "A"), platform.order());
        assertEquals(Duration.ofMillis(50), Duration.between(platform.loadedAt(A), platform.clock().instant()));
        assertEquals(List.of("prepare A 2.0", "unload a", "quiet A", "load A 2.0", "finish"), platform.log().lines());
        assertEquals(List.of("unload a", "finish"), platform.log().lines("unload", "finish"));
        assertTrue(steps.balanced());
        assertEquals(List.of("DISABLE A", "DISABLE A code", "CLEAN A", "VERIFY_CLEAN A", "LOAD A", "LOAD A code", "ENABLE A",
            "ENABLE A code", "COMMANDS A", "FINISH *"), steps.lines());
        platform.assertClean();
    }

    @Test
    void disableKeepsTheEntryAndUnloadDropsIt() throws Exception {
        platform.running(FakePlugin.of("A"));
        var ticket = main(() -> engine.disable(A, steps));
        assertEquals(1, ticket.loaders().size());
        assertEquals(PluginState.DISABLED, platform.state("A"));
        assertEquals(Left.INTACT, engineFailure(() -> engine.disable(A, steps)).left());
        var empty = main(() -> engine.unload(A, steps));
        assertEquals(List.of(), empty.loaders());
        assertEquals(PluginState.NOT_LOADED, platform.state("A"));
        assertEquals(Step.PLAN, engineFailure(() -> engine.unload(A, steps)).step());
        finish();
        platform.assertClean();
    }

    @Test
    void loadRefusesTakenNamesAndMissingDependencies() throws Exception {
        platform.running(FakePlugin.of("A").provides("Old")).disabled(FakePlugin.of("Off"));
        for (var plugin : List.of(FakePlugin.of("a"), FakePlugin.of("OLD"), FakePlugin.of("X").provides("A"),
            FakePlugin.of("Y").required("Nothing"), FakePlugin.of("Z").required("Off"))) {
            var jar = prepare(plugin.write(root.resolve("x.jar")));
            var failure = engineFailure(() -> engine.load(jar, PLAIN, steps));
            assertEquals(Step.LOAD, failure.step());
            assertEquals(Left.REMOVED, failure.left());
        }
        var fine = prepare(FakePlugin.of("W").required("old").write(root.resolve("w.jar")));
        main(() -> engine.load(fine, PLAIN, steps));
        finish();
        assertEquals(List.of("A", "Off", "W"), platform.order());
        platform.assertClean();
    }

    @Test
    void findingsThatNeedDataAreNotAppliedWithoutIt() throws Exception {
        var plugin = FakePlugin.of("A").finding(Feature.TAGS, Support.NEEDS_DATA, "x").finding(Feature.RECIPES, Support.WORKS, "y");
        var jar = prepare(platform.install(plugin));
        assertEquals(List.of(plugin.findings().getFirst()), main(() -> engine.load(jar, PLAIN, steps)).notApplied());
        main(() -> engine.unload(A, steps));
        assertTrue(main(() -> engine.quiet(A)));
        var again = prepare(platform.install(plugin));
        var data = new OpOptions(true, false, DependentsMode.LINKED);
        assertEquals(List.of(), main(() -> engine.load(again, data, steps)).notApplied());
        finish();
        platform.assertClean();
    }

    // ---- prepared jars ----

    @Test
    void aPreparedJarIsUsedExactlyOnce() throws Exception {
        var jar = prepare(platform.install(FakePlugin.of("A")));
        main(() -> engine.load(jar, PLAIN, steps));
        assertThrows(AssertionError.class, () -> main(() -> {
            engine.discard(jar);
            return null;
        }));
        assertViolation("was loaded 1 and discarded 1 times");
    }

    @Test
    void aFailedLoadUsesTheJarUp() throws Exception {
        engine.failOn(Step.ENABLE, "A");
        engine.cleans("A", new CleanCount("listeners", 3));
        var jar = prepare(platform.install(FakePlugin.of("A")));
        var failure = engineFailure(() -> engine.load(jar, PLAIN, steps));
        assertEquals(Step.ENABLE, failure.step());
        assertEquals(Left.REMOVED, failure.left());
        assertEquals(List.of(), failure.ticket().orElseThrow().cleaned());
        assertEquals(List.of(new CleanCount("listeners", 3)), steps.cleaned());
        finish();
        assertEquals(1, engine.prepared().getFirst().loads());
        platform.assertClean();
        assertThrows(AssertionError.class, () -> main(() -> engine.load(jar, PLAIN, steps)));
    }

    @Test
    void aForgottenPreparedJarIsAViolation() throws Exception {
        prepare(platform.install(FakePlugin.of("A")));
        assertTrue(assertThrows(AssertionError.class, platform::assertClean).getMessage().contains("loaded 0 and discarded 0"));
    }

    @Test
    void aForeignPreparedJarIsAViolation() throws Exception {
        var other = FakePlatform.server(root.resolve("other"));
        var future = other.engine().prepare(platform.install(FakePlugin.of("A")), PLAIN);
        other.tasks().runAsync();
        assertThrows(AssertionError.class, () -> main(() -> engine.load(future.get(), PLAIN, steps)));
        assertViolation("not a jar that this engine prepared");
    }

    @Test
    void prepareCanFailOrBeHeld() throws Exception {
        var file = platform.install(FakePlugin.of("A"));
        engine.failOn(Step.PREPARE, "A");
        assertThrows(ExecutionException.class, () -> prepare(file));
        engine.holdPrepare("A");
        var future = engine.prepare(file, PLAIN);
        tasks.runUntilIdle();
        assertFalse(future.isDone());
        engine.releasePrepare("A");
        tasks.runUntilIdle();
        assertEquals(A, future.get().descriptor().id());
        main(() -> {
            engine.discard(future.get());
            return null;
        });
        platform.assertClean();
    }

    // ---- one finish per operation ----

    @Test
    void finishTwiceIsAViolation() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        main(() -> engine.finishOperation(steps));
        assertThrows(AssertionError.class, () -> main(() -> engine.finishOperation(steps)));
        assertViolation("called twice");
    }

    @Test
    void aMissingFinishIsAViolation() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        assertTrue(assertThrows(AssertionError.class, platform::assertClean).getMessage().contains("never called finishOperation"));
        assertThrows(AssertionError.class, () -> main(() -> {
            platform.hooks().after(result());
            return null;
        }));
        assertViolation("Hooks.after before finishOperation");
    }

    @Test
    void finishWithoutAnOperationIsAViolation() {
        assertThrows(AssertionError.class, () -> main(() -> engine.finishOperation(steps)));
        assertViolation("outside an operation");
    }

    @Test
    void workAfterFinishIsAViolation() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        main(() -> engine.finishOperation(steps));
        var jar = prepare(platform.install(FakePlugin.of("A")));
        assertThrows(AssertionError.class, () -> main(() -> engine.load(jar, PLAIN, steps)));
        assertViolation("between finishOperation and Hooks.after");
    }

    @Test
    void hooksMarkTheOperation() throws Exception {
        platform.running(FakePlugin.of("A"), FakePlugin.of("B"));
        var refusal = new Reason(MessageKey.ERROR_IGNORED, List.of("A"));
        platform.hooks().refuse("A", refusal).keeper("B", writer -> writer.put("k", 1));
        var saved = new ArrayList<String>();
        for (var i = 0; i < 2; i++) {
            main(() -> {
                assertEquals(Optional.of(refusal), platform.hooks().askUnload(A));
                assertEquals(Optional.empty(), platform.hooks().askUnload(B));
                platform.hooks().before(Op.RELOAD, List.of(A, B), PLAIN);
                platform.hooks().collectState(B, (key, value) -> saved.add(key + value));
                engine.finishOperation(steps);
                platform.hooks().after(result());
                return null;
            });
        }
        assertEquals(2, engine.finishes());
        assertEquals(2, platform.hooks().results().size());
        assertEquals(List.of("k1", "k1"), saved);
        platform.assertClean();
    }

    @Test
    void failingHooksAreStillCounted() throws Exception {
        platform.hooks().failBefore(new IllegalStateException("before")).failAfter(new IllegalStateException("after"));
        assertThrows(IllegalStateException.class, () -> main(() -> {
            platform.hooks().before(Op.RELOAD, List.of(A), PLAIN);
            return null;
        }));
        main(() -> engine.finishOperation(steps));
        assertThrows(IllegalStateException.class, () -> main(() -> {
            platform.hooks().after(result());
            return null;
        }));
        assertEquals(1, platform.hooks().results().size());
        platform.assertClean();
    }

    // ---- data reload ----

    @Test
    void finishWaitsForTheDataReload() throws Exception {
        load(FakePlugin.of("A"));
        engine.holdData();
        var future = main(() -> engine.dataReload(steps));
        tasks.runUntilIdle();
        assertFalse(future.isDone());
        assertThrows(AssertionError.class, () -> main(() -> engine.finishOperation(steps)));
        engine.releaseData();
        tasks.runUntilIdle();
        assertEquals(List.of(), future.get());
        assertViolation("before the data reload was done");
    }

    @Test
    void dataReloadCanFail() throws Exception {
        load(FakePlugin.of("A"));
        engine.failData();
        var future = main(() -> engine.dataReload(steps));
        tasks.runUntilIdle();
        assertTrue(future.isCompletedExceptionally());
        finish();
        load(FakePlugin.of("B"));
        engine.dataReport(new CleanCount("recipes", 1));
        var again = main(() -> engine.dataReload(steps));
        tasks.runUntilIdle();
        assertEquals(List.of(new CleanCount("recipes", 1)), again.get());
        finish();
        platform.assertClean();
    }

    @Test
    void velocityHasNoDataReloadAndNoScreens() {
        var velocity = FakePlatform.velocity(root.resolve("v"));
        assertTrue(velocity.screens().isEmpty());
        assertTrue(velocity.updateDirectory().isEmpty());
        assertThrows(AssertionError.class, () -> velocity.tasks().callMain(() -> velocity.engine().dataReload(steps)));
        assertThrows(AssertionError.class, velocity::assertClean);
        assertTrue(platform.screens().isPresent());
        assertSame(platform.fakeScreens(), platform.screens().get());
    }

    // ---- scripted failures ----

    @ParameterizedTest
    @EnumSource(Left.class)
    void aFailedUnloadLeavesWhatItSays(Left left) throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.failOn(Step.CLEAN, "a").left(left).residues("thread x");
        var failure = engineFailure(() -> engine.unload(A, steps));
        assertEquals(left, failure.left());
        assertEquals(Step.CLEAN, failure.step());
        assertEquals(A, failure.id());
        assertEquals(List.of("thread x"), failure.residues());
        assertEquals(left != Left.INTACT, failure.ticket().isPresent());
        assertEquals(switch (left) {
            case INTACT -> PluginState.ENABLED;
            case DISABLED_LISTED -> PluginState.DISABLED;
            case REMOVED -> PluginState.NOT_LOADED;
        }, platform.state("A"));
        assertTrue(steps.balanced());
        finish();
        platform.assertClean();
    }

    @Test
    void failuresCanBeLimitedToAVersionAndACount() throws Exception {
        engine.failOn(Step.LOAD, "A").version("2.0").times(2);
        for (var i = 0; i < 2; i++) {
            var bad = prepare(platform.install(FakePlugin.of("A").version("2.0")));
            engineFailure(() -> engine.load(bad, PLAIN, steps));
        }
        var old = prepare(platform.install(FakePlugin.of("A")));
        main(() -> engine.load(old, PLAIN, steps));
        main(() -> engine.unload(A, steps));
        assertTrue(main(() -> engine.quiet(A)));
        var third = prepare(platform.install(FakePlugin.of("A").version("2.0")));
        main(() -> engine.load(third, PLAIN, steps));
        finish();
        platform.assertClean();
    }

    @Test
    void aPluginCanBeStuck() throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.failOn(Step.VERIFY_CLEAN, "A").always();
        engineFailure(() -> engine.unload(A, steps));
        assertEquals(Left.DISABLED_LISTED, engineFailure(() -> engine.unload(A, steps)).left());
        assertEquals(PluginState.DISABLED, platform.state("A"));
        finish();
        platform.assertClean();
    }

    @Test
    void enginesCanHaveDefects() throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.failOn(Step.DISABLE, "A").unchecked(new IllegalStateException("defect"));
        engine.failFinish(new IllegalStateException("finish"));
        assertThrows(IllegalStateException.class, () -> main(() -> engine.unload(A, steps)));
        assertEquals(PluginState.ENABLED, platform.state("A"));
        assertThrows(IllegalStateException.class, () -> main(() -> engine.finishOperation(steps)));
        assertEquals(1, engine.finishes());
        platform.endOperation();
        platform.assertClean();
    }

    @Test
    void scriptsThatTheContractForbidsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> engine.failOn(Step.TRACK, "A"));
        assertThrows(IllegalArgumentException.class, () -> engine.failOn(Step.ENABLE, "A").left(Left.DISABLED_LISTED));
    }

    @Test
    void quietAnswersOncePerTick() throws Exception {
        engine.quiet("A", false, false).neverQuiet("B");
        assertFalse(main(() -> engine.quiet(A)));
        assertFalse(main(() -> engine.quiet(A)));
        assertTrue(main(() -> engine.quiet(A)));
        assertTrue(main(() -> engine.quiet(A)));
        assertFalse(main(() -> engine.quiet(B)));
        platform.assertClean();
        assertThrows(AssertionError.class, () -> main(() -> engine.quiet(A) && engine.quiet(A)));
        assertViolation("twice in one tick");
    }

    @Test
    void costsMoveTheClock() throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.cost(Step.CLEAN, Duration.ofMillis(3)).pluginCost(Step.DISABLE, Duration.ofMillis(20));
        main(() -> engine.unload(A, steps));
        assertEquals(Duration.ofMillis(50 + 23).toNanos(), platform.clock().nanos());
    }

    @Test
    void loadersAreCollectableUnlessLeaked() throws Exception {
        platform.running(FakePlugin.of("A"), FakePlugin.of("B"));
        engine.leak("B");
        var free = main(() -> engine.unload(A, steps)).loaders().getFirst();
        var kept = main(() -> engine.unload(B, steps)).loaders().getFirst();
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && free.get() != null; ) {
            Runtime.getRuntime().gc();
            Thread.sleep(10);
        }
        assertNull(free.get());
        assertNotNull(kept.get());
    }

    // ---- small fakes ----

    @Test
    void linkageAndLeakProbeAnswerAsSet() throws Exception {
        platform.running(FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("C"));
        platform.linkage().link("B", "A", "calls", true).link("C", "A", "name", false)
            .risk("A", new Reason(MessageKey.ERROR_STOPPING, List.of()));
        var infos = main(() -> List.copyOf(platform.plugins()));
        var future = platform.linkage().users(infos.getFirst(), infos.getFirst().jar(), infos.subList(0, 2));
        assertFalse(future.isDone());
        tasks.runAsync();
        assertEquals(List.of(B), List.copyOf(future.get().users().keySet()));
        assertEquals(1, future.get().risks().size());

        var ticket = new UnloadTicket(A, "1", root, List.of(), List.of(), List.of());
        platform.leakProbe().cheap("A", new Holder("thread", "t", true)).deep("A", new Holder("field", "f", false));
        assertEquals("thread", main(() -> platform.leakProbe().cheap(ticket)).getFirst().where());
        var deep = platform.leakProbe().deep(ticket, Duration.ofSeconds(3));
        tasks.runAsync();
        assertEquals("field", deep.get().getFirst().where());
    }

    @Test
    void stateTypesGiveFreshObjects() {
        var place = new FakeStateTypes.Place("world", 3);
        var types = platform.stateTypes();
        assertTrue(types.isServerClass(FakeStateTypes.Weather.class));
        assertFalse(types.isServerClass(String.class));
        assertEquals(Optional.empty(), types.encode("text"));
        var decoded = types.decode(types.encode(place).orElseThrow());
        assertEquals(place, decoded);
        assertFalse(place == decoded);
    }

    @Test
    void pluginInfosShowTheState() throws Exception {
        platform.running(FakePlugin.of("A").required("B").commands("a")).disabled(FakePlugin.of("B")).protect("a");
        var info = main(() -> platform.plugin(new PluginId("a"))).orElseThrow();
        assertTrue(info.isProtected());
        assertEquals(java.util.Set.of(B), info.required());
        assertEquals(PluginState.DISABLED, main(() -> platform.plugin(B)).orElseThrow().state());
        assertEquals(Map.of("a", A), main(platform::commandOwners));
        assertTrue(main(platform::selfCheck).ok());
    }

    @Test
    void configStateIsSetByTheTest() {
        var config = new FakeConfigState();
        assertEquals(Optional.empty(), config.blocked());
        assertEquals(1, config.generation());
        var reason = new Reason(MessageKey.ERROR_CONFIG_UNREADABLE, List.of("x"));
        assertEquals(Optional.of(reason), config.block(reason).blocked());
        assertEquals(Optional.empty(), config.block(null).reloaded().blocked());
        assertEquals(2, config.generation());
    }

    // ---- quiet before load ----

    @Test
    void aLoadAfterAnUnloadNeedsQuiet() throws Exception {
        platform.running(FakePlugin.of("A"), FakePlugin.of("B"));
        var jar = prepare(platform.install(FakePlugin.of("C")));
        main(() -> engine.unload(A, steps));
        main(() -> engine.disable(B, steps));
        assertTrue(main(() -> engine.quiet(A)));
        violation("B is not known to be quiet", () -> engine.load(jar, PLAIN, steps));
    }

    @Test
    void aRestoreNeedsQuietToo() throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.failOn(Step.CLEAN, "A").left(Left.REMOVED);
        var old = prepare(platform.install(FakePlugin.of("A")));
        engineFailure(() -> engine.unload(A, steps));
        violation("A is not known to be quiet", () -> engine.load(old, PLAIN, steps));
    }

    @Test
    void aRollbackAsksAgain() throws Exception {
        platform.running(FakePlugin.of("A"));
        var fresh = prepare(platform.install(FakePlugin.of("A").version("2.0")));
        var old = prepare(platform.install(FakePlugin.of("A").version("2.0")));
        main(() -> engine.unload(A, steps));
        assertTrue(main(() -> engine.quiet(A)));
        main(() -> engine.load(fresh, PLAIN, steps));
        main(() -> engine.unload(A, steps));
        violation("A is not known to be quiet", () -> engine.load(old, PLAIN, steps));
    }

    @Test
    void quietIsNotWaitedForLongerThan40Ticks() throws Exception {
        platform.running(FakePlugin.of("A"));
        engine.neverQuiet("A");
        var early = prepare(platform.install(FakePlugin.of("B")));
        var late = prepare(platform.install(FakePlugin.of("C")));
        main(() -> engine.unload(A, steps));
        for (var i = 0; i < 38; i++) assertFalse(main(() -> engine.quiet(A)));
        assertThrows(AssertionError.class, () -> main(() -> engine.load(early, PLAIN, steps)));
        main(() -> engine.load(late, PLAIN, steps));
        assertEquals(1, platform.violations().found().size());
    }

    @Test
    void nothingToWaitForAfterADeadEntryOrAnIntactPlugin() throws Exception {
        platform.running(FakePlugin.of("A")).disabled(FakePlugin.of("B"));
        engine.failOn(Step.DISABLE, "A");
        engineFailure(() -> engine.unload(A, steps));
        main(() -> engine.unload(B, steps));
        load(FakePlugin.of("B"));
        finish();
        platform.assertClean();
    }

    @Test
    void theNextOperationDoesNotWait() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        finish();
        load(FakePlugin.of("B"));
        finish();
        platform.assertClean();
    }

    // ---- order of hooks ----

    @Test
    void beforeOnlyStartsAnOperation() throws Exception {
        before(A);
        violation("Hooks.before inside an operation", () -> {
            platform.hooks().before(Op.RELOAD, List.of(B), PLAIN);
            return null;
        });
    }

    @Test
    void beforeComesBeforeTheFirstChange() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        assertThrows(AssertionError.class, () -> before(A));
        assertViolation("Hooks.before inside an operation");
    }

    @Test
    void afterComesOnce() throws Exception {
        before(A);
        main(() -> engine.finishOperation(steps));
        hook(() -> platform.hooks().after(result()));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().after(result())));
        assertViolation("Hooks.after outside an operation");
    }

    @Test
    void afterNeedsBefore() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        main(() -> engine.finishOperation(steps));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().after(result())));
        assertViolation("Hooks.after without Hooks.before");
    }

    @Test
    void aMissingAfterIsAViolation() throws Exception {
        before(A);
        main(() -> engine.finishOperation(steps));
        assertTrue(assertThrows(AssertionError.class, platform::assertClean).getMessage().contains("never called Hooks.after"));
        assertThrows(AssertionError.class, () -> before(B));
    }

    @Test
    void anOperationWithoutHooksIsAViolation() throws Exception {
        platform.running(FakePlugin.of("A"));
        main(() -> engine.unload(A, steps));
        main(() -> engine.finishOperation(steps));
        assertTrue(assertThrows(AssertionError.class, platform::assertClean).getMessage().contains("never called Hooks.before"));
    }

    @Test
    void endOperationIsOnlyForTestsWithoutHooks() throws Exception {
        assertThrows(AssertionError.class, platform::endOperation);
        before(A);
        main(() -> engine.finishOperation(steps));
        assertThrows(AssertionError.class, platform::endOperation);
    }

    @Test
    void pluginsThatAreDownAreNotAskedAndSaveNothing() throws Exception {
        platform.running(FakePlugin.of("A")).disabled(FakePlugin.of("B"));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().askUnload(B)));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().askUnload(new PluginId("C"))));
        before(A);
        main(() -> engine.unload(A, steps));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().collectState(A, (key, value) -> {
        })));
        assertEquals(3, platform.violations().found().stream().filter(line -> line.contains("which is down")).count());
    }

    @Test
    void questionsComeBeforeAndStateInsideTheOperation() throws Exception {
        platform.running(FakePlugin.of("A"));
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().collectState(A, (key, value) -> {
        })));
        assertViolation("not between Hooks.before and finishOperation");
        before(A);
        assertThrows(AssertionError.class, () -> hook(() -> platform.hooks().askUnload(A)));
        assertViolation("Hooks.askUnload A inside an operation");
    }

    // ---- same bytes ----

    @Test
    void aJarThatChangedAfterPrepareIsAViolation() throws Exception {
        var jar = prepare(platform.install(FakePlugin.of("A")));
        platform.install(FakePlugin.of("A").version("2.0"));
        violation("the prepared jar has changed", () -> engine.load(jar, PLAIN, steps));
    }

    @Test
    void aJarThatIsGoneIsAViolation() throws Exception {
        var jar = prepare(platform.install(FakePlugin.of("A")));
        Files.delete(jar.jar());
        violation("the prepared jar is gone", () -> engine.load(jar, PLAIN, steps));
    }

    // ---- data reload rules ----

    @Test
    void dataIsReloadedOnce() throws Exception {
        load(FakePlugin.of("A"));
        main(() -> engine.dataReload(steps));
        tasks.runUntilIdle();
        violation("twice in one operation", () -> engine.dataReload(steps));
    }

    @Test
    void dataIsReloadedOnlyAfterALoad() throws Exception {
        engine.failOn(Step.ENABLE, "A");
        var jar = prepare(platform.install(FakePlugin.of("A")));
        engineFailure(() -> engine.load(jar, PLAIN, steps));
        violation("loaded nothing", () -> engine.dataReload(steps));
    }

    @Test
    void nothingButQuietRunsDuringADataReload() throws Exception {
        platform.running(FakePlugin.of("B"));
        load(FakePlugin.of("A"));
        var jar = prepare(platform.install(FakePlugin.of("C")));
        engine.holdData();
        main(() -> engine.dataReload(steps));
        tasks.runUntilIdle();
        assertTrue(main(() -> engine.quiet(B)));
        List<Callable<?>> calls = List.of(() -> engine.unload(B, steps), () -> engine.disable(B, steps), () -> engine.load(jar, PLAIN, steps),
            () -> engine.dataReload(steps), () -> engine.finishOperation(steps), () -> {
                engine.discard(jar);
                return null;
            });
        for (var call : calls) assertThrows(AssertionError.class, () -> main(call::call));
        assertThrows(AssertionError.class, () -> engine.prepare(jar.jar(), PLAIN));
        assertEquals(calls.size() + 1, platform.violations().found().stream().filter(line -> line.contains("before the data reload was done")).count());
    }

    @Test
    void fakeConfigGivesSnapshots() {
        var config = new FakeConfigState();
        var first = config.snapshot();
        assertEquals(config.generation(), first.generation());
        var values = new kr.hirest.plugman.core.config.ConfigValues(first.values().ignoredPlugins(), DependentsMode.OFF, true, true, false,
            first.values().jarStore(), first.values().reports(), first.values().updateCheck());
        assertEquals(DependentsMode.OFF, config.reloaded(values).snapshot().values().dependentsMode());
        assertEquals(first.generation() + 1, config.generation());
    }
}
