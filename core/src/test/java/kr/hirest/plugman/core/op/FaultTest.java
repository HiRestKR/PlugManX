package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaultTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");

    @TempDir
    Path root;
    private OpsFixture f;

    private void start(FakePlugin... plugins) {
        f = new OpsFixture(root, plugins);
    }

    private void start(Map<String, Function<Object[], Object>> overrides, FakePlugin... plugins) {
        f = new OpsFixture(root, false, overrides, plugins);
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private Map<PluginId, Path> update(String name) {
        return Map.of(new PluginId(name), f.platform.installUpdate(FakePlugin.of(name).version("2.0")));
    }

    @Test
    void anExceptionOfTheEngineInUnloadIsRecordedAndThePluginComesBack() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.failOn(Step.DISABLE, "A").unchecked(new IllegalStateException("boom"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        assertEquals(Map.of(A, Outcome.RESTORED), result.outcomes());
        assertEquals("boom", result.failures().getFirst().message());
        assertEquals(Step.DISABLE, result.failures().getFirst().step());
    }

    @Test
    void anExceptionOfTheEngineInLoadRestoresTheOldJar() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.failOn(Step.LOAD, "A").version("2.0").unchecked(new IllegalStateException("late"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, update("A"), "A"));
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        assertEquals("1.0", f.platform.version("A"));
    }

    @Test
    void hooksThatThrowNeverStopTheOperation() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.hooks().failBefore(new IllegalStateException("before")).failAfter(new IllegalStateException("after"))
            .keeper("A", writer -> {
                throw new IllegalStateException("keeper");
            });
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(2, result.residues().size());
        assertTrue(f.state.calls.contains("drop A"));
        assertTrue(f.console.stream().anyMatch(r -> r.key() == MessageKey.STATE_KEEPER_FAILED));
        assertEquals(1, f.engine.finishes());
    }

    @Test
    void errorsFromTheStateTheLeakTrackerAndTheReportAreRecordedNotThrown() throws Exception {
        start(FakePlugin.of("A"));
        f.state.failOpen = new StackOverflowError("deep");
        f.leakFailure = new NoClassDefFoundError("missing");
        f.reportFailure = new OutOfMemoryError("full");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertTrue(result.residues().stream().anyMatch(text -> text.contains("StackOverflowError")));
        assertEquals(3, f.console.stream().filter(r -> r.key() == MessageKey.HOOK_FAILED).count());
        assertFalse(f.ops.busy());
    }

    @Test
    void aNullFutureFromPrepareRefusesTheOperation() throws Exception {
        start(Map.of("prepare", args -> null), FakePlugin.of("A"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertEquals(PluginState.ENABLED, f.platform.state("A"));
    }

    @Test
    void aNullTicketFromUnloadLeavesThePluginStuckAndNamed() throws Exception {
        start(Map.of("unload", args -> null), FakePlugin.of("A"));
        f.capture("A");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.STUCK), result.outcomes());
        assertTrue(result.failures().stream().anyMatch(failure -> failure.message().contains("A")));
    }

    @Test
    void anErrorFromFinishOperationIsAFailureAndAfterStillRuns() throws Exception {
        var holder = new Object[1];
        start(Map.of("finishOperation", args -> {
            ((kr.hirest.plugman.core.testkit.FakeEngine) holder[0]).finishOperation((StepRecorder) args[0]);
            throw new StackOverflowError("finish");
        }), FakePlugin.of("A"));
        holder[0] = f.engine;
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        assertTrue(result.failures().getFirst().message().startsWith("java.lang.StackOverflowError"));
        assertEquals(1, f.platform.hooks().results().size());
    }

    @Test
    void aNullFutureFromTheDataReloadIsAFailureAndTheOperationEnds() throws Exception {
        start(Map.of("dataReload", args -> null), FakePlugin.of("A"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.WITH_DATA, "A"));
        assertFalse(result.success());
        assertEquals(Step.DATA, result.failures().getFirst().step());
        assertEquals(1, f.engine.finishes());
    }

    @Test
    void aCrashOfTheMachineEndsTheBundleWithEverythingAccountedFor() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var old = f.store.running(A).orElseThrow();
        f.engine.neverQuiet("A");
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.until(() -> f.platform.log().lines("quiet").size() == 2);
        f.nanosBoom.set(true);
        f.tasks.tick();
        f.tasks.runUntilIdle();
        var result = future.get();
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
        assertTrue(result.failures().stream().anyMatch(failure -> failure.step() == Step.PLAN));
        assertEquals(1, f.engine.finishes());
        assertEquals(1, f.platform.hooks().results().size());
        assertFalse(f.store.pinned(old));
        assertFalse(f.ops.busy());
    }

    @Test
    void aMachineThatBreaksTwiceStillAnswersAndFreesTheSlot() throws Exception {
        start(FakePlugin.of("A"));
        f.state.onClose = id -> f.instantBoom = true;
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.instantBoom = false;
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
        assertFalse(f.ops.busy());
        assertEquals(1, f.engine.finishes());
    }

    @Test
    void aDisabledPluginIsNotAskedAndReloadsIntoAnEnabledOne() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.disabled(FakePlugin.of("X"));
        f.platform.hooks().refuse("X", Reason.of(MessageKey.ERROR_IGNORED, "X"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "X"));
        assertTrue(result.success());
        assertEquals(List.of(), f.platform.log().lines("ask"));
        assertEquals(PluginState.ENABLED, f.platform.state("X"));
    }

    @Test
    void anUpdateThatCannotBeMovedLeavesEveryUpdateFileWhereItWas() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var jars = new LinkedHashMap<PluginId, Path>();
        jars.put(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0")));
        jars.put(B, f.platform.installUpdate(FakePlugin.of("B").version("2.0")));
        var oldA = Files.readAllBytes(f.platform.jar("A"));
        var targetB = f.platform.pluginsDirectory().resolve("B.jar");
        Files.delete(targetB);
        Files.createDirectory(targetB);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A", "B"));
        assertFalse(result.success());
        assertTrue(Files.exists(jars.get(A)) && Files.exists(jars.get(B)));
        assertEquals(java.util.Arrays.toString(oldA), java.util.Arrays.toString(Files.readAllBytes(f.platform.jar("A"))));
        assertEquals(List.of(), f.platform.log().lines("unload", "load", "before"));
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(A));
    }

    @Test
    void cancellingARunningAllStopsAtTheNextBundle() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("C"));
        f.split = plan -> plan.loadOrder().stream().map(id -> f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), id.name())).toList();
        var holder = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<kr.hirest.plugman.core.model.Result>>();
        f.state.onClose = id -> f.ops.cancel(holder.get());
        holder.set(f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B", "C")));
        var result = f.finish(holder.get());
        assertFalse(result.success());
        assertEquals(Outcome.DONE, result.outcomes().get(A));
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(B));
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(new PluginId("C")));
        assertEquals(1, f.engine.finishes());
        assertFalse(f.ops.busy());
    }

    @Test
    void aVelocityServerReloadsWithoutAnUpdateFolderOrADataReload() throws Exception {
        f = new OpsFixture(root, true, Map.of(), FakePlugin.of("A").kind(kr.hirest.plugman.core.model.PluginKind.VELOCITY));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(List.of("unload A", "load A 1.0"), f.platform.log().lines("unload", "load"));
        assertTrue(f.platform.updateDirectory().isEmpty());
    }
}
