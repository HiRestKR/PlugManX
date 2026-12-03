package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.StoredInfo;
import kr.hirest.plugman.core.util.Hashes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The findings of the C3 review that concern the jar store alone (1, 3, 6, 7, 21, 24, 25).
 */
class StoreFindingsTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");

    @TempDir
    Path root;
    private final List<Reason> console = new CopyOnWriteArrayList<>();
    private final List<JarStore> opened = new ArrayList<>();
    private volatile ConfigValues.JarStore limits = new ConfigValues.JarStore(100, 10, 2);
    private volatile Runnable onLimits = () -> {
    };
    private Path plugins;
    private Path data;
    private Path jars;
    private JarStore store;

    @BeforeEach
    void setUp() throws IOException {
        plugins = Files.createDirectories(root.resolve("plugins"));
        data = plugins.resolve("PlugManX");
        jars = data.resolve("jars");
        store = open();
        store.start();
    }

    @AfterEach
    void close() {
        opened.forEach(JarStore::close);
    }

    private JarStore open() {
        var made = new JarStore(data, new Messages(data, InstantSource.system(), reason -> {
        }), () -> {
            onLimits.run();
            return limits;
        }, InstantSource.system(), console::add, JarStamp::read, () -> {
        }).lockWait(Duration.ofMillis(200));
        opened.add(made);
        return made;
    }

    private Path write(String name, int size, int seed) throws IOException {
        var file = plugins.resolve(name + ".jar");
        var bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L + seed * 1000L));
        return file;
    }

    private static PluginInfo info(PluginId id, String version, Path jar) {
        return new PluginInfo(id, version, PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", jar, Set.of(),
            Set.of(), Set.of(), Set.of(), List.of());
    }

    private StoredJar captured(JarStore in, PluginId id, String version, Path jar) {
        in.recordEnabled(id, jar);
        return in.captureRunning(info(id, version, jar)).stored().orElseThrow();
    }

    private static void damage(Path file) throws IOException {
        var bytes = Files.readAllBytes(file);
        bytes[10] ^= 1;
        Files.write(file, bytes);
    }

    // ---- 1: the rollback source is the jar that runs ----

    @Test
    void aCaptureThatIsSkippedLeavesNoRollbackSourceAndAReason() throws IOException {
        var v1 = captured(store, A, "1", write("A", 2000, 1));
        var jar = write("A", 3000, 2);
        limits = new ConfigValues.JarStore(100, 0, 2);
        store.recordEnabled(A, jar);
        assertEquals(MessageKey.REASON_TOO_LARGE, store.captureRunning(info(A, "2", jar)).skipped().orElseThrow());
        assertTrue(store.running(A).isEmpty(), "v1 is not what runs");
        assertEquals(MessageKey.REASON_TOO_LARGE, store.missing(A).orElseThrow().key());
        assertEquals(List.of(v1.sha256()), store.history(A).stream().map(StoredJar::sha256).toList());
        assertTrue(store.verify(v1));
    }

    @Test
    void anotherJarRecordedAtEnableEndsTheLinkAtOnce() throws IOException {
        var jar = write("A", 2000, 1);
        captured(store, A, "1", jar);
        assertTrue(store.running(A).isPresent());
        store.recordEnabled(A, write("A", 3000, 2));
        assertTrue(store.running(A).isEmpty());
        assertTrue(store.missing(A).isPresent());
    }

    @Test
    void afterARestartTheStoredJarCountsOnlyForTheFileItWasCopiedFrom() throws IOException {
        var jar = write("A", 2000, 1);
        var v1 = captured(store, A, "1", jar);
        store.close();
        var again = open();
        again.start();
        assertTrue(again.running(A).isEmpty(), "nothing was enabled in this run yet");
        again.recordEnabled(A, jar);
        assertEquals(v1.sha256(), again.running(A).orElseThrow().sha256());
        again.recordEnabled(A, write("A", 3000, 2));
        assertTrue(again.running(A).isEmpty(), "the server came back with a new jar");
    }

    // ---- 3: content in the store is checked, not trusted by name ----

    @Test
    void aDamagedStoredFileIsHealedByTheNextKeep() throws IOException {
        var file = write("A", 2000, 7);
        var kept = store.keep(A, file);
        damage(kept.path());
        assertFalse(store.verify(kept));
        var again = store.keep(A, file);
        assertEquals(kept.sha256(), again.sha256());
        assertTrue(store.verify(again), "the displaced jar must really be safe in the store");
    }

    @Test
    void aDamagedRunningCopyIsHealedByTheNextCapture() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(store, A, "1", jar);
        damage(stored.path());
        assertTrue(store.captureRunning(info(A, "1", jar)).stored().isPresent());
        assertTrue(store.verify(stored));
    }

    // ---- 6: the pin is taken under the file lock ----

    @Test
    void aJarKeptPinnedSurvivesAPruneThatWaitedForTheLock() throws Exception {
        limits = new ConfigValues.JarStore(100, 10, 0);
        var file = write("A", 2000, 7);
        var inKeep = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = new AtomicReference<Thread>();
            onLimits = () -> {
                if (first.compareAndSet(null, Thread.currentThread())) {
                    inKeep.countDown();
                    try {
                        go.await(60, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            var kept = pool.submit(() -> store.keepPinned(A, file));
            assertTrue(inKeep.await(60, TimeUnit.SECONDS));
            var pruned = pool.submit(store::prune);
            go.countDown();
            var jar = kept.get(60, TimeUnit.SECONDS);
            pruned.get(60, TimeUnit.SECONDS);
            assertTrue(store.pinned(jar));
            assertTrue(Files.exists(jar.path()), "keepPrevious is 0: only the pin keeps it");
            assertTrue(store.verifyAndPin(jar));
            store.unpin(jar);
            store.unpin(jar);
            store.prune();
            assertFalse(Files.exists(jar.path()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void verifyAndPinRefusesADamagedJarAndPinsNothing() throws IOException {
        var kept = store.keep(A, write("A", 2000, 7));
        damage(kept.path());
        assertFalse(store.verifyAndPin(kept));
        assertFalse(store.pinned(kept));
    }

    // ---- 7: a start that fails never costs the index ----

    @Test
    void aLoadsFolderThatCannotBeEmptiedDoesNotLoseTheIndex() throws IOException {
        var v1 = captured(store, A, "1", write("A", 2000, 1));
        store.close();
        Files.write(Files.createDirectories(jars.resolve("loads").resolve("stuck")).resolve("x"), new byte[1]);
        var again = open();
        again.start();
        captured(again, B, "1", write("B", 2000, 2));
        var index = Files.readString(jars.resolve("index.json"));
        assertTrue(index.contains(v1.sha256()), "the entry of A is gone");
        again.recordEnabled(A, plugins.resolve("A.jar"));
        assertTrue(again.running(A).isPresent());
    }

    @Test
    void aStoreThatWasNeverStartedWritesNothing() throws IOException {
        var v1 = captured(store, A, "1", write("A", 2000, 1));
        store.close();
        var before = Files.readString(jars.resolve("index.json"));
        var unstarted = open();
        var jar = write("B", 2000, 2);
        unstarted.recordEnabled(B, jar);
        assertTrue(unstarted.captureRunning(info(B, "1", jar)).stored().isEmpty());
        assertThrows(IOException.class, () -> unstarted.keep(B, jar));
        assertEquals(before, Files.readString(jars.resolve("index.json")));
        assertTrue(Files.exists(v1.path()));
    }

    // ---- 21: a restore does not make the running jar a stranger ----

    @Test
    void aJarThatWasDisplacedAndRestoredCanStillBeCaptured() throws IOException {
        var jar = write("A", 2000, 1);
        var bytes = Files.readAllBytes(jar);
        store.recordEnabled(A, jar);
        var displaced = store.keepPinned(A, jar);
        Files.write(jar, new byte[]{1, 2, 3});
        store.restore(displaced, jar);
        store.unpin(displaced);
        assertArrayEquals(bytes, Files.readAllBytes(jar));
        assertEquals(Hashes.sha256(jar), store.captureRunning(info(A, "1", jar)).stored().orElseThrow().sha256());
    }

    @Test
    void aRestoreKeepsTheLinkOfACapturedJar() throws IOException {
        var jar = write("A", 2000, 1);
        var v1 = captured(store, A, "1", jar);
        var displaced = store.keepPinned(A, jar);
        Files.write(jar, new byte[]{1, 2, 3});
        store.restore(displaced, jar);
        store.unpin(displaced);
        assertEquals(v1.sha256(), store.running(A).orElseThrow().sha256());
    }

    @Test
    void aRestoreOverAFileThatChangedBeforeItWasDisplacedIsNotTrusted() throws IOException {
        var jar = write("A", 2000, 1);
        store.recordEnabled(A, jar);
        write("A", 2000, 5);
        var displaced = store.keepPinned(A, jar);
        store.restore(displaced, jar);
        store.unpin(displaced);
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, store.captureRunning(info(A, "1", jar)).skipped().orElseThrow());
    }

    // ---- 24: the planner's view ----

    @Test
    void storeFactsGiveThePlannerWhatTheStoreKnows() throws IOException {
        var facts = new StoreFacts(store);
        var jar = write("A", 2000, 1);
        assertTrue(facts.running(A).isEmpty());
        assertEquals(MessageKey.REASON_NOT_CAPTURED, facts.missing(A).orElseThrow().key());
        var v1 = captured(store, A, "1", jar);
        assertEquals(new StoredInfo(v1.sha256(), jar.toAbsolutePath().normalize()), facts.running(A).orElseThrow());
        assertTrue(facts.missing(A).isEmpty());
        assertEquals(jar.toAbsolutePath().normalize(), facts.origin(info(A, "1", v1.path())));
    }

    // ---- 25: one writer per folder ----

    @Test
    void aSecondStoreOnTheSameFolderReadsOnlyUntilTheFirstIsClosed() throws IOException {
        var v1 = captured(store, A, "1", write("A", 2000, 1));
        var part = Files.write(jars.resolve("capture-running.part"), new byte[3]);
        var second = open();
        second.start();
        assertEquals(1, console.stream().filter(r -> r.key() == MessageKey.STORE_READ_ONLY).count(), "one line says it is read-only");
        assertTrue(Files.exists(part), "the copy of the first store is not its to delete");
        second.recordEnabled(A, plugins.resolve("A.jar"));
        assertEquals(v1.sha256(), second.running(A).orElseThrow().sha256());
        var jar = write("B", 2000, 2);
        second.recordEnabled(B, jar);
        assertTrue(second.captureRunning(info(B, "1", jar)).stored().isEmpty());
        assertEquals(1, console.size());
        Files.delete(part);
        store.close();
        var third = open();
        third.start();
        assertEquals(64, captured(third, B, "1", jar).sha256().length());
        assertEquals(1, console.size());
    }
}
