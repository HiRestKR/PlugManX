package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shutdown (contract K23) in every state, with the server stopping and with only PlugManX being disabled.
 */
class ShutdownTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");

    @TempDir
    Path root;
    private OpsFixture f;
    private boolean checkClean = true;

    @BeforeEach
    void setUp() {
        f = new OpsFixture(root, FakePlugin.of("A").kind(PluginKind.BUKKIT), FakePlugin.of("B").required("A"));
    }

    @AfterEach
    void clean() {
        f.close();
        if (checkClean) f.platform.assertClean();
        else assertEquals(List.of(), f.platform.violations().found());
    }

    private void shutdown(boolean stopping) throws Exception {
        f.platform.stopping(stopping);
        f.tasks.callMain(() -> {
            f.ops.shutdown();
            return null;
        });
    }

    private Map<PluginId, Path> updates() {
        var jars = new LinkedHashMap<PluginId, Path>();
        jars.put(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0").kind(PluginKind.BUKKIT)));
        jars.put(B, f.platform.installUpdate(FakePlugin.of("B").version("2.0").required("A")));
        return jars;
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopWhilePrepareIsStillRunningRefusesAndDiscardsWhatArrivesLater(boolean stopping) throws Exception {
        f.engine.holdPrepare("A");
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.tasks.runAsync();
        shutdown(stopping);
        var result = future.get();
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertFalse(f.ops.busy());
        f.engine.releasePrepare("A");
        f.tasks.runUntilIdle();
        assertEquals(List.of(), f.platform.log().lines("unload", "load", "finish"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopBeforeGateRefuses(boolean stopping) throws Exception {
        f.platform.stopping(stopping);
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.tasks.main(() -> f.ops.shutdown());
        f.tasks.runUntilIdle();
        assertFalse(future.get().success());
        assertEquals(List.of(), f.platform.log().lines("unload", "load", "finish", "before"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopWhileAPluginIsNotQuietLoadsItOnlyWhenTheServerStays(boolean stopping) throws Exception {
        f.engine.neverQuiet("A").mayLoadUnquiet();
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.until(() -> f.platform.log().lines("quiet").size() == 2);
        shutdown(stopping);
        var result = future.get();
        assertEquals(1, f.engine.finishes());
        if (stopping) {
            assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
            assertEquals(Step.QUIET, result.failures().getFirst().step());
            assertEquals(List.of(), f.platform.log().lines("load"));
        } else {
            assertEquals(Map.of(A, Outcome.DONE), result.outcomes(), "a plugin never stays down because PlugManX is disabled");
            assertEquals(1, f.platform.log().lines("load").size());
            assertTrue(result.residues().stream().anyMatch(line -> line.contains("A")), result.residues().toString());
        }
        f.tasks.runUntilIdle();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopWhileTheOldJarsArePreparedLoadsOnlyTheReadyOnesWhenTheServerStays(boolean stopping) throws Exception {
        f.capture("A");
        f.capture("B");
        f.engine.failOn(Step.LOAD, "A").version("2.0");
        var future = f.ops.run(f.targets(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), "A", "B"), "A"));
        f.until(() -> f.engine.prepared().size() == 3);
        f.engine.holdPrepare("B");
        f.tasks.tick();
        assertTrue(f.ops.busy());
        shutdown(stopping);
        var result = future.get();
        assertEquals(1, f.engine.finishes());
        if (stopping) {
            assertEquals(Map.of(A, Outcome.DOWN, B, Outcome.DOWN), result.outcomes());
            assertEquals(List.of("begin A 2.0"), f.platform.log().lines("load", "begin", "complete"));
        } else {
            assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.DOWN), result.outcomes());
            assertEquals("1.0", f.platform.version("A"));
        }
        f.engine.releasePrepare("B");
        f.tasks.runUntilIdle();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopWhileTheDataReloadRuns(boolean stopping) throws Exception {
        checkClean = false;
        f.engine.holdData();
        f.engine.finishMayInterruptData();
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.WITH_DATA, "A"));
        f.tasks.runUntilIdle();
        assertTrue(f.ops.busy());
        shutdown(stopping);
        Result result = future.get();
        assertEquals(Step.DATA, result.failures().getFirst().step());
        assertEquals(stopping ? 0 : 1, f.engine.finishes(), "only a stopping server skips it");
        assertEquals(stopping ? 0 : 1, f.platform.log().lines("after").size());
        f.engine.releaseData();
        f.tasks.runUntilIdle();
        assertFalse(f.ops.busy());
    }

    @Test
    void stopAfterTheDataReloadWhenOnlyPlugManXGoesFinishesTheOperation() throws Exception {
        f.engine.holdData();
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.WITH_DATA, "A"));
        f.tasks.runUntilIdle();
        f.engine.releaseData();
        f.platform.stopping(false);
        f.tasks.callMain(() -> {
            f.ops.shutdown();
            return null;
        });
        assertTrue(future.get().success());
        assertEquals(1, f.engine.finishes());
        assertEquals(1, f.reports.size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void stopBeforeTrackWritesTheReportAtOnce(boolean stopping) throws Exception {
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && !future.isDone(); ) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertTrue(future.isDone());
        assertEquals(0, f.reports.size());
        shutdown(stopping);
        assertEquals(1, f.reports.size());
        assertEquals(1, f.tracked.size());
    }

    @Test
    void queuedPlansAndNewOnesAreRefusedAfterShutdown() throws Exception {
        f.engine.holdPrepare("A");
        var first = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        var second = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "B"));
        f.tasks.runAsync();
        shutdown(true);
        assertFalse(first.get().success());
        assertFalse(second.get().success());
        assertFalse(f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "B")).get().success());
        f.engine.releasePrepare("A");
        f.tasks.runUntilIdle();
        assertFalse(f.ops.busy());
    }

    @Test
    void stopBetweenTheBundlesOfAllSkipsTheRest() throws Exception {
        f.split = plan -> plan.loadOrder().stream().map(id -> f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), id.name())).toList();
        var closes = new int[1];
        f.state.onClose = id -> closes[0]++;
        CompletableFuture<Result> future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B"));
        while (closes[0] < 1) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        shutdown(false);
        var result = future.get();
        assertFalse(result.success());
        assertEquals(Outcome.DONE, result.outcomes().get(A));
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(B));
        assertEquals(1, f.engine.finishes());
        assertTrue(f.reports.size() >= 1);
    }
}
