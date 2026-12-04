package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Hashes;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

class JarStoreTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final long MTIME = 1_700_000_000_000L;

    @TempDir
    Path root;
    private final List<Reason> console = new CopyOnWriteArrayList<>();
    private volatile ConfigValues.JarStore limits = new ConfigValues.JarStore(100, 10, 2);
    private volatile JarStamp.Reader reader = JarStamp::read;
    private volatile Runnable afterRead = () -> {
    };
    private Path plugins;
    private Path data;
    private Path jars;
    private JarStore store;
    private final List<JarStore> opened = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        plugins = Files.createDirectories(root.resolve("plugins"));
        data = plugins.resolve("PlugManX");
        jars = data.resolve("jars");
        store = open();
        store.start();
    }

    @AfterEach
    void noPartsLeft() throws IOException {
        opened.forEach(JarStore::close);
        try (var files = Files.list(jars)) {
            assertEquals(List.of(), files.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".part")).toList());
        }
    }

    private JarStore open() {
        var made = new JarStore(data, new Messages(data, InstantSource.system(), reason -> {
        }), () -> limits, InstantSource.system(), console::add, path -> reader.read(path), () -> afterRead.run());
        opened.add(made);
        return made;
    }

    /**
     * The server starts again: the old store is closed, a new one reads the folder.
     */
    private JarStore restart() {
        store.close();
        var again = open();
        again.start();
        return again;
    }

    private Path write(String name, int size, int seed) throws IOException {
        var file = plugins.resolve(name + ".jar");
        var bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, FileTime.fromMillis(MTIME));
        return file;
    }

    private static PluginInfo info(PluginId id, String version, Path jar, boolean isProtected) {
        return new PluginInfo(id, version, PluginKind.PAPER, PluginState.ENABLED, isProtected, List.of(), "", jar, Set.of(),
            Set.of(), Set.of(), Set.of(), List.of());
    }

    private Capture capture(PluginId id, String version, Path jar) {
        store.recordEnabled(id, jar);
        return store.captureRunning(info(id, version, jar, false));
    }

    private StoredJar captured(PluginId id, String version, Path jar) {
        return capture(id, version, jar).stored().orElseThrow();
    }

    private long skippedLines() {
        return console.stream().filter(r -> r.key() == MessageKey.STORE_SKIPPED).count();
    }

    @Test
    void captureKeepsTheRunningJar() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        assertEquals(Hashes.sha256(jar), stored.sha256());
        assertEquals("1.0", stored.version());
        assertEquals(2000, stored.size());
        assertEquals(jar.toAbsolutePath().normalize(), stored.origin());
        assertEquals(jars.resolve(stored.sha256() + ".jar"), stored.path());
        assertArrayEquals(Files.readAllBytes(jar), Files.readAllBytes(stored.path()));
        assertTrue(store.verify(stored));
        assertEquals(stored, store.running(new PluginId("a")).orElseThrow());
        assertTrue(store.missing(A).isEmpty());
        assertEquals(List.of(), store.history(A));
    }

    @Test
    void aFileThatChangesWhileItIsCopiedIsNotCaptured() throws IOException {
        var jar = write("A", 2000, 1);
        afterRead = () -> {
            try {
                Files.write(jar, new byte[2000]);
                Files.setLastModifiedTime(jar, FileTime.fromMillis(MTIME + 5000));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        };
        var capture = capture(A, "1.0", jar);
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, capture.skipped().orElseThrow());
        assertTrue(store.running(A).isEmpty());
        assertEquals(1, skippedLines());
    }

    @Test
    void aJarChangedAfterItWasEnabledIsNotCaptured() throws IOException {
        var jar = write("A", 2000, 1);
        store.recordEnabled(A, jar);
        write("A", 3000, 2);
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, store.captureRunning(info(A, "1.0", jar, false)).skipped().orElseThrow());
        assertTrue(store.running(A).isEmpty());
    }

    @Test
    void aUploadThatKeepsTheTimestampsStillShowsInTheStamp() throws IOException {
        var changed = new AtomicReference<>(FileTime.fromMillis(1000));
        var key = new AtomicReference<Object>("inode-1");
        reader = path -> {
            var real = JarStamp.read(path);
            return new JarStamp(real.size(), real.modified(), changed.get(), key.get());
        };
        var jar = write("A", 1000, 1);
        store.recordEnabled(A, jar);
        write("A", 1000, 2);
        var info = info(A, "1.0", jar, false);
        assertEquals(Files.getLastModifiedTime(jar), FileTime.fromMillis(MTIME));

        changed.set(FileTime.fromMillis(2000));
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, store.captureRunning(info).skipped().orElseThrow());
        changed.set(FileTime.fromMillis(1000));
        key.set("inode-2");
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, store.captureRunning(info).skipped().orElseThrow());
        key.set("inode-1");
        assertTrue(store.captureRunning(info).stored().isPresent(), "an equal stamp is what decides");
    }

    @Test
    void aReplacedFileOnTheRealFileSystemChangesTheStamp() throws IOException {
        var jar = write("A", 1000, 1);
        store.recordEnabled(A, jar);
        var before = JarStamp.read(jar);
        var upload = write("upload", 1000, 2);
        Files.setLastModifiedTime(upload, Files.getLastModifiedTime(jar));
        Files.move(upload, jar, StandardCopyOption.REPLACE_EXISTING);
        assumeFalse(JarStamp.read(jar).equals(before), "this file system gives the new file the old change time and file key");
        assertEquals(MessageKey.REASON_CHANGED_SINCE_LOAD, store.captureRunning(info(A, "1.0", jar, false)).skipped().orElseThrow());
    }

    @Test
    void aJarThatWasNeverRecordedIsNotCaptured() throws IOException {
        var jar = write("A", 1000, 1);
        assertEquals(MessageKey.REASON_NOT_CAPTURED, store.captureRunning(info(A, "1.0", jar, false)).skipped().orElseThrow());
        var why = store.missing(A).orElseThrow();
        assertEquals(MessageKey.REASON_NOT_CAPTURED, why.key());
        assertEquals(List.of(), why.args());
    }

    @Test
    void protectedPluginsAreLeftAlone() throws IOException {
        var jar = write("A", 1000, 1);
        store.recordEnabled(A, jar);
        assertTrue(store.captureRunning(info(A, "1.0", jar, true)).stored().isEmpty());
        assertEquals(List.of(), console);
    }

    @Test
    void aTooBigJarIsSkippedWithOneWarning() throws IOException {
        limits = new ConfigValues.JarStore(100, 1, 2);
        var jar = write("A", 1_100_000, 1);
        assertEquals(MessageKey.REASON_TOO_LARGE, capture(A, "1.0", jar).skipped().orElseThrow());
        assertEquals(MessageKey.REASON_TOO_LARGE, capture(A, "1.0", jar).skipped().orElseThrow());
        assertEquals(1, skippedLines());
    }

    @Test
    void aCaptureThatCannotFitIsRefusedAndNeverEvictsARunningJar() throws IOException {
        limits = new ConfigValues.JarStore(1, 10, 2);
        var first = captured(A, "1.0", write("A", 600_000, 1));
        var second = capture(B, "1.0", write("B", 600_000, 2));
        assertEquals(MessageKey.REASON_STORE_FULL, second.skipped().orElseThrow());
        assertTrue(Files.exists(first.path()));
        assertEquals(1, filesInStore());
    }

    @Test
    void aNewVersionTakesTheSpaceOfTheOldOneWhenOnlyThatFits() throws IOException {
        limits = new ConfigValues.JarStore(1, 10, 2);
        var old = captured(A, "1.0", write("A", 600_000, 1));
        var newer = captured(A, "2.0", write("A", 600_000, 2));
        assertFalse(Files.exists(old.path()));
        assertEquals(newer, store.running(A).orElseThrow());
        assertEquals(List.of(), store.history(A));
    }

    @Test
    void aPinnedJarIsNeverEvictedAndTheCaptureWaits() throws IOException {
        limits = new ConfigValues.JarStore(1, 10, 2);
        var old = captured(A, "1.0", write("A", 600_000, 1));
        store.pin(old);
        var newer = write("A", 600_000, 2);
        // Windows sees a rewrite in place only by its modification time; Linux also by ctime.
        Files.setLastModifiedTime(newer, FileTime.fromMillis(MTIME + 1000));
        assertEquals(MessageKey.REASON_STORE_FULL, capture(A, "2.0", newer).skipped().orElseThrow());
        assertTrue(Files.exists(old.path()));
        // 2.0 runs now: the stored 1.0 is no longer what runs, so it is kept only as an older jar.
        assertTrue(store.running(A).isEmpty());
        assertEquals(List.of(old.sha256()), store.history(A).stream().map(StoredJar::sha256).toList());
        store.unpin(old);
        assertTrue(capture(A, "2.0", newer).stored().isPresent());
        assertFalse(Files.exists(old.path()));
    }

    @Test
    void historyIsKeptByCountAndAPinnedJarStaysUntilItIsReleased() throws IOException {
        limits = new ConfigValues.JarStore(100, 10, 1);
        var v1 = captured(A, "1", write("A", 1000, 1));
        store.pin(v1);
        captured(A, "2", write("A", 1000, 2));
        var v3 = captured(A, "3", write("A", 1000, 3));
        assertEquals(List.of("2", "1"), store.history(A).stream().map(StoredJar::version).toList());
        store.unpin(v1);
        store.prune();
        assertEquals(List.of("2"), store.history(A).stream().map(StoredJar::version).toList());
        assertFalse(Files.exists(v1.path()));
        assertEquals(v3, store.running(A).orElseThrow());
    }

    @Test
    void aRunningJarSurvivesEvenWhenTheStoreIsOverItsLimit() throws IOException {
        var stored = captured(A, "1.0", write("A", 2000, 1));
        limits = new ConfigValues.JarStore(0, 10, 0);
        store.prune();
        assertTrue(Files.exists(stored.path()));
        assertEquals(stored, store.running(A).orElseThrow());
    }

    @Test
    void aDamagedStoredFileIsDetected() throws IOException {
        var stored = captured(A, "1.0", write("A", 2000, 1));
        var bytes = Files.readAllBytes(stored.path());
        bytes[10] ^= 1;
        Files.write(stored.path(), bytes);
        assertFalse(store.verify(stored));
        assertTrue(store.missing(A).isEmpty(), "the size is still right: only verify reads the bytes");
        Files.write(stored.path(), new byte[5]);
        assertFalse(store.verify(stored));
        assertEquals(MessageKey.REASON_STORED_DAMAGED, store.missing(A).orElseThrow().key());
        Files.delete(stored.path());
        assertFalse(store.verify(stored));
    }

    @Test
    void theOriginOfARolledBackPluginIsTheNewJarInPlugins() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        assertEquals(jar, store.origin(info(A, "1.0", jar, false)));
        assertEquals(jar.toAbsolutePath().normalize(), store.origin(info(A, "1.0", stored.path(), false)));
    }

    @Test
    void aJarThatRunsFromTheStoreBecomesTheRunningOneAgain() throws IOException {
        var plugin = write("A", 2000, 1);
        var v1 = captured(A, "1", plugin);
        var v2 = captured(A, "2", write("A", 2000, 2));
        assertEquals(v2, store.running(A).orElseThrow());
        var back = store.captureRunning(info(A, "1", v1.path(), false)).stored().orElseThrow();
        assertEquals(v1.sha256(), back.sha256());
        assertEquals(v1.sha256(), store.running(A).orElseThrow().sha256());
        assertEquals(plugin.toAbsolutePath().normalize(), back.origin());
        assertEquals(List.of(v2.sha256()), store.history(A).stream().map(StoredJar::sha256).toList());
        assertEquals(MessageKey.REASON_NOT_CAPTURED, store.captureRunning(info(A, "1", jars.resolve("loads").resolve("x.jar"), false)).skipped().orElseThrow());
    }

    @Test
    void theIndexSurvivesARestart() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        var again = restart();
        again.recordEnabled(A, jar);
        assertEquals(stored, again.running(A).orElseThrow());
        assertTrue(again.verify(stored));
        assertEquals(List.of(), console);
    }

    @Test
    void theIndexIsWrittenInOneMove() throws IOException {
        captured(A, "1.0", write("A", 2000, 1));
        assertFalse(Files.exists(jars.resolve("index.json.tmp")));
        assertEquals(1, StoreIndex.parse(Files.readString(jars.resolve("index.json"))).plugins().size());
    }

    @Test
    void aBrokenIndexIsSetAsideAndTheStoreGoesOn() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        Files.writeString(jars.resolve("index.json"), "{ not json");
        var again = restart();
        assertEquals(MessageKey.STORE_INDEX_BROKEN, console.getFirst().key());
        try (var files = Files.list(jars)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().startsWith("index.json.broken-")));
        }
        assertTrue(again.running(A).isEmpty());
        assertTrue(Files.exists(stored.path()), "the file stays; it is only without an owner");
        again.recordEnabled(A, jar);
        assertEquals(stored.sha256(), again.captureRunning(info(A, "1.0", jar, false)).stored().orElseThrow().sha256());
    }

    @Test
    void aMissingFileAndLeftoversAreCleanedAtStart() throws IOException {
        var stored = captured(A, "1.0", write("A", 2000, 1));
        Files.delete(stored.path());
        Files.write(jars.resolve("capture-x.part"), new byte[3]);
        Files.write(jars.resolve("loads").resolve("old.jar"), new byte[3]);
        var again = restart();
        again.recordEnabled(A, plugins.resolve("A.jar"));
        assertTrue(again.running(A).isEmpty());
        assertEquals(List.of(), again.history(A));
        assertFalse(Files.exists(jars.resolve("capture-x.part")));
        assertFalse(Files.exists(jars.resolve("loads").resolve("old.jar")));
    }

    @Test
    void aFileOfTheWrongSizeIsDroppedAtStart() throws IOException {
        var stored = captured(A, "1.0", write("A", 2000, 1));
        Files.write(stored.path(), new byte[7]);
        var again = restart();
        again.recordEnabled(A, plugins.resolve("A.jar"));
        assertTrue(again.running(A).isEmpty());
        assertEquals(List.of(), again.history(A));
    }

    @Test
    void keepAndRestoreGiveTheBytesBack() throws IOException {
        var displaced = write("A", 2000, 7);
        var kept = store.keep(A, displaced);
        assertEquals("", kept.version());
        assertTrue(store.running(A).isEmpty());
        assertEquals(List.of(kept.sha256()), store.history(A).stream().map(StoredJar::sha256).toList());
        var target = plugins.resolve("restored.jar");
        Files.write(target, new byte[5]);
        store.restore(kept, target);
        assertArrayEquals(Files.readAllBytes(displaced), Files.readAllBytes(target));
        assertFalse(Files.exists(plugins.resolve("restored.jar.plugman-part")));

        var bytes = Files.readAllBytes(kept.path());
        bytes[0] ^= 1;
        Files.write(kept.path(), bytes);
        var other = Files.write(plugins.resolve("other.jar"), new byte[]{1, 2, 3});
        assertThrows(IOException.class, () -> store.restore(kept, other));
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(other));
        assertFalse(Files.exists(plugins.resolve("other.jar.plugman-part")));
    }

    @Test
    void keepingTheRunningJarAddsNothing() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        assertEquals(stored.sha256(), store.keep(A, jar).sha256());
        assertEquals("1.0", store.running(A).orElseThrow().version());
        assertEquals(List.of(), store.history(A));
        assertEquals(1, filesInStore());
    }

    @Test
    void copiesForLoadAreUniqueAndStayInsideTheStore() throws IOException {
        var jar = write("A", 2000, 1);
        var one = store.copyForLoad(jar);
        var two = store.copyForLoad(jar);
        assertTrue(one.startsWith(jars.resolve("loads")) && two.startsWith(jars.resolve("loads")));
        assertTrue(!one.equals(two));
        assertArrayEquals(Files.readAllBytes(jar), Files.readAllBytes(two));
        store.deleteLoadCopy(one);
        assertFalse(Files.exists(one));
        store.deleteLoadCopy(jar);
        assertTrue(Files.exists(jar));
        assertTrue(Files.exists(store.copyForLoad(captured(A, "1.0", jar))));
    }

    @Test
    void aPluginThatRunsFromACopyForLoadHasARollbackSourceAndTheOriginInPlugins() throws IOException {
        var jar = write("A", 2000, 1);
        var copy = store.copyForLoad(jar);
        store.recordEnabled(A, copy);
        var running = info(A, "1.0", copy, false);
        assertEquals(jar.toAbsolutePath().normalize(), store.origin(running));
        var stored = store.captureRunning(running).stored().orElseThrow();
        assertEquals(Hashes.sha256(jar), stored.sha256());
        assertEquals(jar.toAbsolutePath().normalize(), stored.origin());
        assertTrue(store.verify(stored));
        assertTrue(store.missing(A).isEmpty());
        assertFalse(store.deleteLoadCopy(copy), "the plugin runs from it");
        assertTrue(Files.exists(copy));
    }

    @Test
    void aCopyIsFreeToDeleteOnceTheNextJarRuns() throws IOException {
        var jar = write("A", 2000, 1);
        var copy = store.copyForLoad(jar);
        store.recordEnabled(A, copy);
        assertFalse(store.deleteLoadCopy(copy));
        write("A", 2000, 2);
        store.recordEnabled(A, jar);
        assertTrue(store.deleteLoadCopy(copy));
        assertFalse(Files.exists(copy));
    }

    @Test
    void aCopyOfAStoredJarKeepsTheOriginOfTheStoredJar() throws IOException {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "1.0", jar);
        var copy = store.copyForLoad(stored);
        store.recordEnabled(A, copy);
        var back = store.captureRunning(info(A, "1.0", copy, false)).stored().orElseThrow();
        assertEquals(stored.sha256(), back.sha256());
        assertEquals(jar.toAbsolutePath().normalize(), back.origin());
        assertEquals(1, filesInStore());
        assertEquals(jar.toAbsolutePath().normalize(), store.origin(info(A, "1.0", copy, false)));
    }

    @Test
    void readsNeverWaitForACopyThatIsRunning() throws Exception {
        var jar = write("A", 2000, 1);
        var stored = captured(A, "0", jar);
        var inCopy = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        afterRead = () -> {
            inCopy.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var other = write("B", 2000, 2);
        store.recordEnabled(B, other);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            var future = pool.submit(() -> store.captureRunning(info(B, "1.0", other, false)));
            assertTrue(inCopy.await(60, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
                assertEquals(stored, store.running(A).orElseThrow());
                assertTrue(store.missing(A).isEmpty());
                assertEquals(jar, store.origin(info(A, "0", jar, false)));
                store.pin(stored);
                store.unpin(stored);
                store.recordEnabled(A, jar);
            });
            release.countDown();
            assertTrue(future.get(60, TimeUnit.SECONDS).stored().isPresent());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private long filesInStore() throws IOException {
        try (var files = Files.list(jars)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".jar")).count();
        }
    }
}
