package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Findings 1, 2, 4 and 5 of the C3 review: which jar a rollback brings back and what happens to the files of an update.
 */
class DataFindingsTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");

    @TempDir
    Path root;
    private OpsFixture f;

    private void start(FakePlugin... plugins) {
        f = new OpsFixture(root, plugins);
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private Path inPlugins(String file) {
        return f.platform.pluginsDirectory().resolve(file);
    }

    private Path inUpdate(String file) {
        return f.platform.updateDirectory().orElseThrow().resolve(file);
    }

    private Plan reload(Path update) {
        return f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A");
    }

    private static void damage(Path file) throws IOException {
        var bytes = Files.readAllBytes(file);
        bytes[10] ^= 1;
        Files.write(file, bytes);
    }

    // ---- 1 ----

    @Test
    void aFailedReloadAfterASkippedCaptureNeverBringsBackAnOlderVersion() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.state.onClose = id -> {
            try {
                Files.setLastModifiedTime(inPlugins("A.jar"), FileTime.fromMillis(1_600_000_000_000L));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        };
        assertTrue(f.run(reload(f.platform.installUpdate(FakePlugin.of("A").version("2.0")))).success());
        f.state.onClose = id -> {
        };
        assertEquals("2.0", f.platform.version("A"));
        assertTrue(f.store.running(A).isEmpty(), "2.0 was not captured, and 1.0 is not what runs");
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, f.store.missing(A).orElseThrow().key());

        f.engine.failOn(Step.LOAD, "A").version("3.0");
        var result = f.run(reload(f.platform.installUpdate(FakePlugin.of("A").version("3.0"))));
        assertFalse(result.success());
        assertFalse(result.rolledBack());
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
        assertEquals(List.of(), f.platform.order());
        assertEquals(List.of("load A 2.0", "load A 3.0"), f.platform.log().lines("load"));
    }

    // ---- 2 ----

    @Test
    void aQueuedOperationOnTheSamePluginRollsBackToWhatTheFirstOneLoaded() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var second = f.platform.installUpdate(FakePlugin.of("A").authors("second build"));
        var first = f.ops.run(reload(second));
        f.until(() -> !Files.exists(second));
        var loadedByFirst = Files.readAllBytes(inPlugins("A.jar"));
        var queued = f.ops.run(reload(f.platform.installUpdate(FakePlugin.of("A").authors("third build"))));
        f.until(first::isDone);
        assertTrue(first.get().success());
        f.engine.failOn(Step.LOAD, "A");
        var result = f.finish(queued);
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.RESTORED), result.outcomes());
        assertTrue(result.rolledBack());
        assertArrayEquals(loadedByFirst, Files.readAllBytes(f.platform.jar("A")), "the jar that ran when the second operation began");
    }

    /**
     * Runs the first reload with async tasks under the control of the test and returns its TRACK, not yet run.
     */
    private Runnable firstReloadWithoutItsTrack(java.util.ArrayDeque<Runnable> deferred) throws Exception {
        f.capture("A");
        f.tasks.asyncOn(deferred::add);
        var first = f.ops.run(reload(f.platform.installUpdate(FakePlugin.of("A").authors("second build"))));
        while (!first.isDone()) {
            while (!deferred.isEmpty()) deferred.poll().run();
            f.tasks.tick();
        }
        assertTrue(first.get().success());
        assertEquals(1, deferred.size(), "only TRACK of the first operation is left");
        return deferred.poll();
    }

    @Test
    void prepareWaitsForTheCaptureThatAnEarlierOperationStillOwes() throws Exception {
        start(FakePlugin.of("A"));
        var deferred = new java.util.ArrayDeque<Runnable>();
        var track = firstReloadWithoutItsTrack(deferred);
        var loadedByFirst = Files.readAllBytes(inPlugins("A.jar"));
        var third = f.platform.installUpdate(FakePlugin.of("A").authors("third build"));
        var queued = f.ops.run(reload(third));
        f.tasks.tick();
        deferred.poll().run();
        assertTrue(Files.exists(third), "PREPARE went on before the jar that runs was captured");
        assertTrue(deferred.isEmpty());
        assertEquals(1, f.platform.log().lines("prepare").size());
        track.run();
        while (!deferred.isEmpty()) deferred.poll().run();
        f.tasks.asyncOn(null);
        assertFalse(Files.exists(third));
        f.engine.failOn(Step.LOAD, "A");
        var result = f.finish(queued);
        assertEquals(Map.of(A, Outcome.RESTORED), result.outcomes());
        assertArrayEquals(loadedByFirst, Files.readAllBytes(f.platform.jar("A")));
    }

    @Test
    void aCaptureThatDoesNotComeIsWaitedForThirtySecondsThenThePluginCountsAsNotStored() throws Exception {
        start(FakePlugin.of("A"));
        var deferred = new java.util.ArrayDeque<Runnable>();
        var track = firstReloadWithoutItsTrack(deferred);
        var third = f.platform.installUpdate(FakePlugin.of("A").authors("third build"));
        var queued = f.ops.run(reload(third));
        f.tasks.tick();
        deferred.poll().run();
        f.tasks.asyncOn(null);
        f.engine.failOn(Step.LOAD, "A");
        f.tasks.advance(java.time.Duration.ofSeconds(29));
        assertTrue(Files.exists(third));
        assertFalse(queued.isDone());
        f.tasks.advance(java.time.Duration.ofSeconds(2));
        var result = f.finish(queued);
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
        assertFalse(result.rolledBack());
        assertTrue(f.console.stream().anyMatch(line -> line.key() == MessageKey.STORE_SKIPPED), "no line says why A is not stored");
        track.run();
    }

    // ---- 4 ----

    @Test
    void anUpdateWithAnotherFileNameDisplacesTheJarThatRuns() throws Exception {
        start(FakePlugin.of("A"));
        var old = Files.readAllBytes(inPlugins("A.jar"));
        var update = FakePlugin.of("A").version("2.0").write(inUpdate("A-2.0.jar"));
        var result = f.run(reload(update));
        assertTrue(result.success());
        assertEquals("2.0", f.platform.version("A"));
        assertEquals(inPlugins("A-2.0.jar"), f.platform.jar("A"));
        assertFalse(Files.exists(inPlugins("A.jar")), "two jars of A are left in plugins/");
        assertFalse(Files.exists(update));
        assertArrayEquals(old, Files.readAllBytes(f.store.history(A).getFirst().path()));
        assertFalse(f.store.pinned(f.store.history(A).getFirst()));
    }

    @Test
    void aRefusedUpdateWithAnotherFileNamePutsBothFilesBackUnderTheirNames() throws Exception {
        start(FakePlugin.of("A"));
        var old = Files.readAllBytes(inPlugins("A.jar"));
        var update = FakePlugin.of("A").version("2.0").write(inUpdate("A-2.0.jar"));
        var bytes = Files.readAllBytes(update);
        var future = f.ops.run(reload(update));
        f.until(() -> !Files.exists(update));
        f.config.reloaded();
        var result = f.finish(future);
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertArrayEquals(bytes, Files.readAllBytes(update));
        assertArrayEquals(old, Files.readAllBytes(inPlugins("A.jar")));
        assertFalse(Files.exists(inPlugins("A-2.0.jar")));
        f.store.history(A).forEach(jar -> assertFalse(f.store.pinned(jar)));
    }

    @Test
    void anUpdateFileNamedLikeTheJarOfAnotherPluginIsRefused() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var jarOfB = Files.readAllBytes(inPlugins("B.jar"));
        var update = FakePlugin.of("A").version("2.0").write(inUpdate("B.jar"));
        var result = f.run(reload(update));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertArrayEquals(jarOfB, Files.readAllBytes(inPlugins("B.jar")), "the jar of B was overwritten");
        assertTrue(Files.exists(update));
        assertEquals(List.of(), f.platform.log().lines("unload", "load", "before"));
        assertEquals("1.0", f.platform.version("A"));
    }

    @Test
    void anUpdateForAPluginThatDoesNotRunReplacesItsOwnJarOfThatName() throws Exception {
        start(FakePlugin.of("B"));
        var old = Files.readAllBytes(f.platform.install(FakePlugin.of("A")));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var result = f.run(f.plan(Op.LOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"));
        assertTrue(result.success(), "the jar of the same plugin is not something else");
        assertEquals("2.0", f.platform.version("A"));
        assertEquals(inPlugins("A.jar"), f.platform.jar("A"));
        assertArrayEquals(old, Files.readAllBytes(f.store.history(A).getFirst().path()));
    }

    @Test
    void anUpdateForAPluginThatDoesNotRunNeverReplacesTheJarOfAnotherPlugin() throws Exception {
        start(FakePlugin.of("B"));
        var jarOfB = Files.readAllBytes(inPlugins("B.jar"));
        var update = FakePlugin.of("A").version("2.0").write(inUpdate("B.jar"));
        var result = f.run(f.plan(Op.LOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"));
        assertFalse(result.success());
        assertArrayEquals(jarOfB, Files.readAllBytes(inPlugins("B.jar")));
        assertTrue(Files.exists(update));
        assertEquals(List.of(), f.platform.log().lines("load"));
    }

    // ---- 5 ----

    @Test
    void anUpdateUploadedWhileTheOperationIsRefusedIsNotOverwritten() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var future = f.ops.run(reload(update));
        f.until(() -> !Files.exists(update));
        var uploaded = Files.readAllBytes(FakePlugin.of("A").version("3.0").authors("somebody").write(update));
        f.config.reloaded();
        var result = f.finish(future);
        assertFalse(result.success());
        assertArrayEquals(uploaded, Files.readAllBytes(update), "the upload was overwritten");
        var displaced = f.store.history(A).getFirst();
        assertTrue(f.store.pinned(displaced), "what could not be put back stays");
        assertTrue(f.console.stream().anyMatch(line -> line.key() == MessageKey.STORE_UPDATE_NOT_TAKEN_BACK));
    }

    @Test
    void aJarUploadedIntoPluginsWhileTheOperationIsRefusedIsNotMovedAway() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var future = f.ops.run(reload(update));
        f.until(() -> !Files.exists(update));
        var uploaded = Files.readAllBytes(FakePlugin.of("A").version("3.0").authors("somebody").write(inPlugins("A.jar")));
        f.config.reloaded();
        var result = f.finish(future);
        assertFalse(result.success());
        assertArrayEquals(uploaded, Files.readAllBytes(inPlugins("A.jar")), "the upload was moved or replaced");
        assertFalse(Files.exists(update));
        assertTrue(f.store.pinned(f.store.history(A).getFirst()));
        assertTrue(f.console.stream().anyMatch(line -> line.key() == MessageKey.STORE_UPDATE_NOT_TAKEN_BACK));
    }

    @Test
    void aDisplacedJarThatCannotBeRestoredStaysPinnedAndNothingIsMoved() throws Exception {
        start(FakePlugin.of("A"));
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        var future = f.ops.run(reload(update));
        f.until(() -> !Files.exists(update));
        var displaced = f.store.history(A).getFirst();
        damage(displaced.path());
        f.config.reloaded();
        var result = f.finish(future);
        assertFalse(result.success());
        assertTrue(f.store.pinned(displaced), "the only copy lost its pin");
        assertTrue(Files.exists(inPlugins("A.jar")), "plugins/ is left without a jar of A");
        assertTrue(f.console.stream().anyMatch(line -> line.key() == MessageKey.STORE_UPDATE_NOT_TAKEN_BACK));
    }
}
