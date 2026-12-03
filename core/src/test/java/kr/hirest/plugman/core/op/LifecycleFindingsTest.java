package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Findings 10 to 18, 22 and 23 of the C3 review: shutdown, cancel, crashes, the whole-plan check, the result line.
 */
class LifecycleFindingsTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");

    @TempDir
    Path root;
    private OpsFixture f;
    private boolean checkClean = true;

    private void start(FakePlugin... plugins) {
        f = new OpsFixture(root, plugins);
    }

    @AfterEach
    void clean() {
        f.close();
        if (checkClean) f.platform.assertClean();
    }

    private Path inPlugins(String file) {
        return f.platform.pluginsDirectory().resolve(file);
    }

    private Plan reload(String name) {
        return f.plan(Op.RELOAD, OpsFixture.PLAIN, name);
    }

    private Plan update(Path file) {
        return f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, file), "A");
    }

    private int logged(String call) {
        return f.platform.log().lines(call).size();
    }

    /**
     * PlugManX is being disabled: onDisable runs on the main thread, in no task of its own.
     */
    private void shutdownNow() throws Exception {
        f.platform.stopping(false);
        f.tasks.asMain(() -> {
            f.ops.shutdown();
            return null;
        });
    }

    // ---- 10 ----

    @Test
    void aBrokenMachineStillFinishesTheOperationOfTheEngine() throws Exception {
        start(FakePlugin.of("A"));
        checkClean = false;
        f.engine.neverQuiet("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> logged("quiet") == 1);
        var field = java.util.Arrays.stream(Operations.class.getDeclaredFields()).filter(one -> one.getType() == OperationRun.class).findFirst().orElseThrow();
        field.setAccessible(true);
        var run = (OperationRun) field.get(f.ops);
        f.tasks.callMain(() -> {
            run.broke(new IllegalStateException("second crash"));
            run.broke(new IllegalStateException("third crash"));
            return null;
        });
        assertFalse(future.get().success());
        assertEquals(1, f.engine.finishes(), "the engine must not keep the state of a dead operation");
        assertFalse(f.ops.busy());
    }

    @Test
    void aMachineThatBreaksBeforeTheHooksFinishesNothing() throws Exception {
        start(FakePlugin.of("A"));
        checkClean = false;
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.tasks.runAsync();
        f.tasks.tick();
        f.tasks.runAsync();
        var field = java.util.Arrays.stream(Operations.class.getDeclaredFields()).filter(one -> one.getType() == OperationRun.class).findFirst().orElseThrow();
        field.setAccessible(true);
        var run = (OperationRun) field.get(f.ops);
        f.tasks.callMain(() -> {
            run.broke(new IllegalStateException("crash"));
            return null;
        });
        assertFalse(future.get().success());
        assertEquals(0, f.engine.finishes());
    }

    @Test
    void shutdownWhileTheUpdateIsBeingInstalledTakesItBackAndPreparesNothing() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var old = Files.readAllBytes(inPlugins("A.jar"));
        var plan = update(update);
        var test = Thread.currentThread();
        var inInstall = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        var parked = new AtomicBoolean();
        f.onLimits = () -> {
            if (Thread.currentThread() == test || !parked.compareAndSet(false, true)) return;
            inInstall.countDown();
            try {
                go.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var pool = Executors.newSingleThreadExecutor();
        try {
            f.tasks.asyncOn(pool);
            var future = f.ops.run(plan);
            f.tasks.tick();
            assertTrue(inInstall.await(60, TimeUnit.SECONDS), "the installer never reached the store");
            f.platform.stopping(false);
            f.tasks.callMain(() -> {
                f.ops.shutdown();
                return null;
            });
            assertTrue(future.isDone());
            assertFalse(future.get().success());
            go.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS));
        } finally {
            go.countDown();
            pool.shutdownNow();
            f.tasks.asyncOn(null);
        }
        f.tasks.rejecting(false).runUntilIdle();
        assertTrue(Files.exists(update), "the update file stayed in plugins/");
        assertArrayEquals(old, Files.readAllBytes(inPlugins("A.jar")));
        assertEquals(0, logged("prepare"), "the engine was asked to prepare after the shutdown");
        f.store.history(A).forEach(jar -> assertFalse(f.store.pinned(jar), "a pin leaked"));
        assertFalse(f.ops.busy());
    }

    // ---- 25: a TRACK that already runs on another thread ----

    @Test
    void shutdownWaitsTwoSecondsForATrackThatRunsElsewhereAndSaysSoWhenThatIsNotEnough() throws Exception {
        start(FakePlugin.of("A"));
        var deferred = new java.util.ArrayDeque<Runnable>();
        f.tasks.asyncOn(deferred::add);
        var future = f.ops.run(reload("A"));
        while (!future.isDone()) {
            while (!deferred.isEmpty()) deferred.poll().run();
            f.tasks.tick();
        }
        f.tasks.asyncOn(null);
        var track = deferred.poll();
        var test = Thread.currentThread();
        var inTrack = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        f.onLimits = () -> {
            if (Thread.currentThread() == test) return;
            inTrack.countDown();
            try {
                go.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var pool = Executors.newSingleThreadExecutor();
        try {
            var running = pool.submit(track);
            assertTrue(inTrack.await(60, TimeUnit.SECONDS));
            shutdownNow();
            assertEquals(0, f.reports.size());
            assertTrue(f.console.stream().anyMatch(line -> line.key() == MessageKey.HOOK_TRACK_TIMEOUT),
                "nothing says that the report is not written yet");
            go.countDown();
            running.get(60, TimeUnit.SECONDS);
            assertEquals(1, f.reports.size());
        } finally {
            go.countDown();
            pool.shutdownNow();
        }
    }

    // ---- 11 ----

    @Test
    void aRefusalThatTheDisableOfPlugManXCutsOffStillAnswersAndTakesTheUpdateBack() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var bytes = Files.readAllBytes(update);
        var old = Files.readAllBytes(inPlugins("A.jar"));
        var future = f.ops.run(update(update));
        f.until(() -> !Files.exists(update));
        f.config.reloaded();
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && logged("discard") == 0; ) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertEquals(1, logged("discard"));
        assertFalse(future.isDone(), "the update files go back before the result");
        f.tasks.disable();
        shutdownNow();
        assertTrue(future.isDone(), "nobody waits for a refusal that was cut off");
        assertFalse(future.get().success());
        assertArrayEquals(bytes, Files.readAllBytes(update));
        assertArrayEquals(old, Files.readAllBytes(inPlugins("A.jar")));
        assertEquals(1, f.lines.size());
        assertFalse(f.ops.busy());
    }

    @Test
    void aBundleRefusalThatNeverGotItsTaskIsAnsweredAtShutdown() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var refused = new Plan(Op.RELOAD, List.of(), false, OpsFixture.PLAIN, List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
            Optional.of(Reason.of(MessageKey.REFUSED_NOT_FOUND, "A")), "none");
        var second = reload("B");
        f.split = plan -> List.of(refused, second);
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B"));
        f.tasks.disable();
        shutdownNow();
        assertTrue(future.isDone());
        assertFalse(future.get().success());
        assertEquals(1, f.lines.size());
        assertFalse(f.ops.busy());
        assertEquals(0, logged("unload"));
    }

    // ---- 12 ----

    @Test
    void aPluginThatBecameQuietIsAskedOnceMoreAtShutdownAndLoads() throws Exception {
        start(FakePlugin.of("A"));
        f.engine.quiet("A", false, true);
        var future = f.ops.run(reload("A"));
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && logged("quiet") == 0; ) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertEquals(1, logged("quiet"));
        f.tasks.cancelQueued();
        f.tasks.tick();
        shutdownNow();
        var result = future.get(60, TimeUnit.SECONDS);
        assertEquals(2, logged("quiet"), "it was not asked in the tick of the shutdown");
        assertEquals(Map.of(A, Outcome.DONE), result.outcomes());
        assertEquals(1, f.engine.finishes());
    }

    // ---- 13 ----

    @Test
    void anOperationWhoseFutureWasCancelledAndThatThenBreaksStillFreesTheSlot() throws Exception {
        start(FakePlugin.of("A"));
        var holder = new AtomicReference<CompletableFuture<Result>>();
        f.state.onClose = id -> {
            holder.get().cancel(false);
            f.instantBoom = true;
        };
        holder.set(f.ops.run(reload("A")));
        f.tasks.runUntilIdle();
        f.instantBoom = false;
        f.state.onClose = id -> {
        };
        assertTrue(holder.get().isCancelled());
        assertFalse(f.ops.busy(), "the slot is held for good");
        assertTrue(f.run(reload("A")).success());
    }

    // ---- 14 ----

    @Test
    void aRefusalWhoseResultCannotBeBuiltStillEndsTheOperation() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.hooks().refuse("A", Reason.of(MessageKey.ERROR_IGNORED, "A"));
        f.instantBoom = true;
        var future = f.ops.run(reload("A"));
        try {
            f.tasks.runUntilIdle();
        } catch (IllegalStateException escaped) {
            assertEquals("clock", escaped.getMessage());
        }
        f.instantBoom = false;
        assertTrue(future.isDone(), "the queue is blocked for good");
        assertFalse(future.get().success());
        assertFalse(f.ops.busy());
        assertEquals(0, logged("unload"));
    }

    // ---- 16 ----

    @Test
    void cancellingWhileAPrepareHangsEndsTheOperationAndTheLateJarIsDiscarded() throws Exception {
        start(FakePlugin.of("A"));
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> logged("prepare") == 1);
        assertTrue(f.ops.cancel(future));
        f.tasks.runUntilIdle();
        assertTrue(future.isDone(), "the queue is stuck behind a prepare that does not answer");
        assertFalse(future.get().success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), future.get().outcomes());
        assertFalse(f.ops.busy());
        f.engine.releasePrepare("A");
        f.tasks.runUntilIdle();
        assertEquals(1, f.engine.prepared().getFirst().discards());
        assertEquals(0, logged("unload"));
    }

    // ---- 17 ----

    @Test
    void aJarThatArrivesWhileTheClockFailsIsStillBookedAndDiscarded() throws Exception {
        start(FakePlugin.of("A"));
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> logged("prepare") == 1);
        f.nanosBoom.set(true);
        f.engine.releasePrepare("A");
        var result = f.finish(future);
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertEquals(1, f.engine.prepared().getFirst().discards(), "the jar was neither loaded nor discarded");
    }

    // ---- 18 ----

    @Test
    void aCrashInGateBeforeAnythingWasTouchedTakesTheUpdateBack() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var bytes = Files.readAllBytes(update);
        var old = Files.readAllBytes(inPlugins("A.jar"));
        var future = f.ops.run(update(update));
        f.until(() -> f.engine.prepared().size() == 1);
        f.nanosBoom.set(true);
        var result = f.finish(future);
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertTrue(Files.exists(update), "the result says untouched, but the update file stayed in plugins/");
        assertArrayEquals(bytes, Files.readAllBytes(update));
        assertArrayEquals(old, Files.readAllBytes(inPlugins("A.jar")));
        f.store.history(A).forEach(jar -> assertFalse(f.store.pinned(jar), "the pin of the displaced jar leaked"));
        assertEquals(0, logged("before"));
    }

    // ---- 15 ----

    @Test
    void aJarReplacedSincePlanningIsNotLoadedWhenTheFirstBundleIsRefusedEarly() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var bundles = List.of(reload("A"), reload("B"));
        f.split = plan -> bundles;
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B");
        FakePlugin.of("B").version("9.0").authors("somebody").write(inPlugins("B.jar"));
        f.engine.failOn(kr.hirest.plugman.core.model.Step.PREPARE, "A");
        var result = f.run(plan);
        assertFalse(result.success());
        assertEquals("1.0", f.platform.version("B"), "a jar nobody inspected was loaded");
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(B));
        assertEquals(0, logged("load"));
    }

    @Test
    void aJarReplacedWhileAnEarlierBundleRanIsNotLoaded() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var bundles = List.of(reload("A"), reload("B"));
        f.split = plan -> bundles;
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B");
        var replaced = new AtomicBoolean();
        f.state.onClose = id -> {
            if (replaced.compareAndSet(false, true)) FakePlugin.of("B").version("9.0").authors("somebody").write(inPlugins("B.jar"));
        };
        var result = f.run(plan);
        assertFalse(result.success());
        assertEquals(Outcome.DONE, result.outcomes().get(A));
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(B));
        assertEquals("1.0", f.platform.version("B"), "a jar nobody inspected was loaded");
    }

    // ---- 22 ----

    @Test
    void theCodeOfHooksIsNotOwnTimeAndTheFingerprintOfTheGateIs() throws Exception {
        start(FakePlugin.of("A"));
        var plan = reload("A");
        f.hookCost = Duration.ofMillis(7);
        f.fingerprintCost = Duration.ofMillis(3);
        var result = f.run(plan);
        f.hookCost = Duration.ZERO;
        f.fingerprintCost = Duration.ZERO;
        assertTrue(result.success());
        assertEquals("PLUGMAN-RESULT op=reload plugin=A ok=true rolledBack=false ms=3", f.lines.getFirst());
        assertTrue(result.timings().stream().filter(timing -> timing.pluginCode()).mapToLong(timing -> timing.mainNanos()).sum()
            >= Duration.ofMillis(28).toNanos(), "askUnload, before, collectState and after are code of plugins");
    }

    // ---- 23 ----

    @Test
    void aRefusedPlanWithoutTargetsIsNotCalledStar() throws Exception {
        start(FakePlugin.of("A"));
        var refused = new Plan(Op.RELOAD, List.of(), false, OpsFixture.PLAIN, List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
            Optional.of(Reason.of(MessageKey.REFUSED_NOT_FOUND, "Nope")), "none");
        assertFalse(f.ops.run(refused).get().success());
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=- ok=false rolledBack=false ms=0"), f.lines);
    }

    @Test
    void aStaleSplitListsTheSkipsOfThePlanOnce() throws Exception {
        start(FakePlugin.of("A"));
        var skip = new Skip(new PluginId("Z"), Reason.of(MessageKey.SKIP_GENTLE));
        var p = f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A");
        var plan = f.stamped(new Plan(p.op(), p.targets(), true, p.options(), p.unloadOrder(), p.loadOrder(), p.jars(), p.findings(),
            List.of(skip), p.risks(), p.refusal(), ""));
        f.split = whole -> List.of(new Plan(Op.RELOAD, List.of(), false, OpsFixture.PLAIN, List.of(), List.of(), Map.of(), List.of(),
            whole.skipped(), List.of(), Optional.of(Reason.of(MessageKey.ERROR_PLAN_STALE)), "stale"));
        var result = f.run(plan);
        assertFalse(result.success());
        assertEquals(List.of(skip), result.skipped());
    }
}
