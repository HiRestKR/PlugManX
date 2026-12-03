package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationsTest {
    private static final PluginId A = new PluginId("A");

    @TempDir
    Path root;
    private OpsFixture f;

    @BeforeEach
    void setUp() {
        f = new OpsFixture(root, FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("B"));
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private List<String> calls(String... names) {
        return f.platform.log().lines(names);
    }

    @Test
    void theRemainingBundlesOfATickAreMeasuredFromOneListing() throws Exception {
        f.close();
        f = new OpsFixture(root, FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("C"), FakePlugin.of("D"), FakePlugin.of("E"));
        f.split = plan -> plan.loadOrder().stream().map(id -> f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), id.name())).toList();
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B", "C", "D", "E");
        var before = new int[]{-1};
        var most = new int[1];
        f.onHook = name -> {
            if (name.equals("after")) before[0] = f.platform.listings();
            if (name.equals("before") && before[0] >= 0) most[0] = Math.max(most[0], f.platform.listings() - before[0]);
        };
        assertTrue(f.run(plan).success());
        assertTrue(most[0] <= 2, "one listing for all remaining bundles and one for the GATE, not one per bundle: " + most[0]);
        assertEquals(0, f.platform.planListings(), "a fingerprint takes no snapshot");
    }

    @Test
    void reloadOfOnePluginRunsEveryStateInOrder() throws Exception {
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(Map.of(A, Outcome.DONE), result.outcomes());
        assertFalse(result.rolledBack());
        assertEquals(List.of("ask A", "before RELOAD [A]", "unload A", "quiet A", "load A 1.0", "finish", "after RELOAD true"),
            calls("ask", "before", "unload", "quiet", "load", "finish", "after"));
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=A ok=true rolledBack=false ms=0"), f.lines);
        assertFalse(f.ops.busy());
    }

    @Test
    void aBundleOfThreeComesDownAndUpInDependencyOrder() throws Exception {
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B", "C"));
        assertTrue(result.success());
        assertEquals(List.of("unload C", "unload B", "unload A", "begin A 1.0", "begin B 1.0", "begin C 1.0",
            "complete A", "complete B", "complete C"), calls("unload", "load", "begin", "complete"));
        assertEquals(Map.of(A, Outcome.DONE, new PluginId("B"), Outcome.DONE, new PluginId("C"), Outcome.DONE), result.outcomes());
        assertEquals(1, f.engine.finishes());
    }

    @Test
    void anUpdateFileMovesIntoPluginsAndTheOldJarStaysInTheStore() throws Exception {
        f.capture("A");
        var old = f.store.running(A).orElseThrow();
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"));
        assertTrue(result.success());
        assertEquals("2.0", f.platform.version("A"));
        assertFalse(Files.exists(update));
        assertEquals(f.platform.pluginsDirectory().resolve("A.jar"), f.platform.jar("A"));
        assertTrue(f.store.verify(old));
        assertEquals("2.0", f.store.running(A).orElseThrow().version());
        assertEquals(List.of(old.sha256()), f.store.history(A).stream().map(s -> s.sha256()).toList());
    }

    @Test
    void aSlowPluginIsWaitedForButNotLongerThanTwoSeconds() throws Exception {
        f.engine.quiet("A", false, false, true);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        var wait = result.timings().stream().filter(t -> t.step() == Step.QUIET).mapToLong(t -> t.waitNanos()).sum();
        assertEquals(Duration.ofMillis(100).toNanos(), wait);
        assertEquals(3, calls("quiet").size());
    }

    @Test
    void aPluginThatNeverGetsQuietIsLoadedAfterTwoSecondsWithAResidue() throws Exception {
        f.engine.neverQuiet("A");
        var start = f.platform.clock().nanos();
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertTrue(f.platform.clock().nanos() - start >= Duration.ofSeconds(2).toNanos());
        assertEquals(1, result.residues().size());
        assertEquals(40, calls("quiet").size());
    }

    @Test
    void theDataReloadRunsOnceBetweenLoadAndFinish() throws Exception {
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.WITH_DATA, "A"));
        assertTrue(result.success());
        assertEquals(List.of("load A 1.0", "data", "finish"), calls("load", "data", "finish"));
    }

    @Test
    void stateIsOnlyKeptForAReload() throws Exception {
        f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertEquals(List.of("open {A=1.0}", "seal", "close"), f.state.calls);
        f.state.calls.clear();
        f.run(f.plan(Op.UNLOAD, OpsFixture.PLAIN, "C"));
        assertEquals(List.of(), f.state.calls);
    }

    @Test
    void ownMainTimeLeavesOutTheCodeOfPlugins() throws Exception {
        f.engine.cost(Step.CLEAN, Duration.ofMillis(4)).pluginCost(Step.DISABLE, Duration.ofMillis(9));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertEquals("PLUGMAN-RESULT op=reload plugin=A ok=true rolledBack=false ms=4", f.lines.getFirst());
        assertTrue(result.timings().stream().anyMatch(t -> t.pluginCode() && t.mainNanos() == Duration.ofMillis(9).toNanos()));
    }

    @Test
    void unloadDisableEnableAndLoad() throws Exception {
        assertTrue(f.run(f.plan(Op.UNLOAD, OpsFixture.PLAIN, "C")).success());
        assertEquals(PluginState.NOT_LOADED, f.platform.state("C"));
        assertTrue(f.run(f.plan(Op.DISABLE, OpsFixture.PLAIN, "B")).success());
        assertEquals(PluginState.DISABLED, f.platform.state("B"));
        assertTrue(f.run(f.plan(Op.ENABLE, OpsFixture.PLAIN, "B")).success());
        assertEquals(PluginState.ENABLED, f.platform.state("B"));
        f.platform.install(FakePlugin.of("D"));
        var loaded = f.run(f.plan(Op.LOAD, OpsFixture.PLAIN, "D"));
        assertTrue(loaded.success());
        assertEquals(PluginState.ENABLED, f.platform.state("D"));
        assertEquals(Map.of(new PluginId("D"), Outcome.DONE), loaded.outcomes());
    }

    @Test
    void trackWatchesTheLoadersCapturesTheNewJarAndWritesTheReport() throws Exception {
        f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B"));
        assertEquals(2, f.tracked.size());
        assertEquals(1, f.reports.size());
        assertTrue(f.store.running(A).isPresent());
        assertTrue(f.store.running(new PluginId("B")).isPresent());
    }

    @Test
    void aPlanThatIsARefusalNeverRuns() throws Exception {
        var refused = new kr.hirest.plugman.core.model.Plan(Op.RELOAD, List.of(), false, OpsFixture.PLAIN, List.of(), List.of(), Map.of(), List.of(),
            List.of(), List.of(), java.util.Optional.of(Reason.of(MessageKey.ERROR_IGNORED, "A")), "fp");
        var result = f.run(refused);
        assertFalse(result.success());
        assertEquals(1, result.failures().size());
        assertEquals(List.of(), calls("unload", "load", "finish"));
    }

    @Test
    void aPrepareThatFailsRefusesAndDiscardsTheRest() throws Exception {
        f.engine.failOn(Step.PREPARE, "B");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B", "C"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED, new PluginId("B"), Outcome.UNTOUCHED, new PluginId("C"), Outcome.UNTOUCHED), result.outcomes());
        assertEquals(List.of(), calls("unload", "load", "finish", "before", "after"));
        assertEquals(PluginState.ENABLED, f.platform.state("A"));
    }

    @Test
    void aStalePlanIsRefusedAndTheUpdateFileGoesBack() throws Exception {
        f.capture("A");
        var oldBytes = Files.readAllBytes(f.platform.jar("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var updateBytes = Files.readAllBytes(update);
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"));
        f.until(() -> !Files.exists(update));
        f.config.reloaded();
        var result = f.finish(future);
        assertFalse(result.success());
        assertEquals(List.of(), calls("unload", "load", "finish", "before"));
        assertTrue(Files.exists(update));
        assertEquals(java.util.Arrays.toString(updateBytes), java.util.Arrays.toString(Files.readAllBytes(update)));
        assertEquals(java.util.Arrays.toString(oldBytes), java.util.Arrays.toString(Files.readAllBytes(f.platform.jar("A"))));
        assertEquals("1.0", f.platform.version("A"));
    }

    @Test
    void aPluginThatDoesNotWantToGoRefusesTheBundle() throws Exception {
        f.platform.hooks().refuse("B", Reason.of(MessageKey.ERROR_IGNORED, "B"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B"));
        assertFalse(result.success());
        assertEquals(List.of(), calls("unload", "before", "finish"));
    }

    @Test
    void aStoppingServerRefuses() throws Exception {
        f.platform.stopping(true);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        assertEquals(List.of(), calls("unload", "load", "finish"));
    }

    @Test
    void plansWaitInOrderAndTheSeventeenthQueuedOneIsRefused() throws Exception {
        var futures = new ArrayList<java.util.concurrent.CompletableFuture<kr.hirest.plugman.core.model.Result>>();
        for (var i = 0; i < 18; i++) futures.add(f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, i % 2 == 0 ? "A" : "B")));
        assertTrue(f.ops.busy());
        assertTrue(f.ops.runningText().isPresent());
        assertTrue(futures.get(17).isDone());
        assertFalse(futures.get(17).get().success());
        f.tasks.runUntilIdle();
        for (var i = 0; i < 17; i++) assertTrue(futures.get(i).get().success(), "plan " + i);
        var loads = calls("load");
        assertEquals("load A 1.0", loads.get(0));
        assertEquals("load B 1.0", loads.get(1));
        assertEquals(17, loads.size());
        assertFalse(f.ops.busy());
    }

    @Test
    void aWaitingPlanCanBeCancelledAndOneBeforeGateNeverTouchesAnything() throws Exception {
        var first = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        var second = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "B"));
        var third = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "C"));
        assertTrue(f.ops.cancel(second));
        assertTrue(f.ops.cancel(first));
        f.tasks.runUntilIdle();
        assertFalse(first.get().success());
        assertFalse(second.get().success());
        assertTrue(third.get().success());
        assertEquals(List.of("unload C", "load C 1.0"), calls("unload", "load"));
    }

    @Test
    void aListenerOfThePostEventCanQueueTheNextOperation() throws Exception {
        var next = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<kr.hirest.plugman.core.model.Result>>();
        f.state.onClose = id -> {
            if (next.get() == null) {
                assertTrue(f.ops.busy());
                next.set(f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A")));
            }
        };
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertTrue(f.finish(next.get()).success());
        assertEquals(2, f.engine.finishes());
    }
}
