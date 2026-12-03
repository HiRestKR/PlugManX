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
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Copies for loading (contract A22): one folder per JVM session, an origin file beside every copy, and a link of the
 * running instance to the jar in plugins/ that survives a restart of the server.
 */
class LoadCopiesTest {
    private static final PluginId A = new PluginId("A");
    private static final long MTIME = 1_700_000_000_000L;

    @TempDir
    Path root;
    private final List<Reason> console = new CopyOnWriteArrayList<>();
    private final List<JarStore> opened = new ArrayList<>();
    private Path plugins;
    private Path data;
    private Path loads;

    @BeforeEach
    void setUp() throws IOException {
        plugins = Files.createDirectories(root.resolve("plugins"));
        data = plugins.resolve("PlugManX");
        loads = data.resolve("jars").resolve("loads");
    }

    @AfterEach
    void close() {
        opened.forEach(JarStore::close);
    }

    private JarStore start(String session) {
        var made = new JarStore(data, new Messages(data, InstantSource.system(), reason -> {
        }), () -> new ConfigValues.JarStore(100, 10, 2), InstantSource.system(), console::add, JarStamp::read, () -> {
        }, session);
        opened.add(made);
        made.start();
        return made;
    }

    private JarStore restart(JarStore old, String session) {
        old.close();
        return start(session);
    }

    private Path write(String name, int seed) throws IOException {
        var file = plugins.resolve(name + ".jar");
        var bytes = new byte[2000];
        new Random(seed).nextBytes(bytes);
        Files.write(file, bytes);
        Files.setLastModifiedTime(file, FileTime.fromMillis(MTIME));
        return file;
    }

    private static PluginInfo info(Path jar) {
        return new PluginInfo(A, "1.0", PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", jar, Set.of(), Set.of(),
            Set.of(), Set.of(), List.of());
    }

    private static Path sidecar(Path copy) {
        return copy.resolveSibling(copy.getFileName() + ".origin");
    }

    @Test
    void theFolderOfASessionIsNamedAfterTheStartOfTheJvmAndItsPid() throws IOException {
        var store = new JarStore(data, new Messages(data, InstantSource.system(), reason -> {
        }), () -> new ConfigValues.JarStore(100, 10, 2), InstantSource.system(), console::add);
        opened.add(store);
        store.start();
        var copy = store.copyForLoad(write("A", 1));
        assertEquals(ManagementFactory.getRuntimeMXBean().getStartTime() + "-" + ProcessHandle.current().pid(),
            copy.getParent().getFileName().toString());
        assertEquals(loads, copy.getParent().getParent());
    }

    @Test
    void aCopyHasAnOriginFileAndDeletingTheCopyRemovesIt() throws IOException {
        var store = start("1-1");
        var jar = write("A", 1);
        var copy = store.copyForLoad(jar);
        assertEquals(jar.toAbsolutePath().normalize().toString(), Files.readString(sidecar(copy), StandardCharsets.UTF_8));
        assertTrue(store.deleteLoadCopy(copy));
        assertFalse(Files.exists(copy));
        assertFalse(Files.exists(sidecar(copy)));
    }

    @Test
    void onlyAFileDirectlyInsideTheSessionFolderIsEverDeleted() throws IOException {
        var store = start("1-1");
        var jar = write("A", 1);
        var foreign = Files.write(Files.createDirectories(loads.resolve("9-9")).resolve("x.jar"), new byte[3]);
        var stray = Files.write(loads.resolve("y.jar"), new byte[3]);
        var copy = store.copyForLoad(jar);
        assertFalse(store.deleteLoadCopy(foreign));
        assertFalse(store.deleteLoadCopy(stray));
        assertFalse(store.deleteLoadCopy(jar));
        assertFalse(store.deleteLoadCopy(sidecar(copy)));
        assertFalse(store.releaseLoadCopy(foreign));
        assertTrue(Files.exists(foreign) && Files.exists(stray) && Files.exists(jar) && Files.exists(sidecar(copy)));
    }

    @Test
    void otherSessionsAreClearedAtStartAndTheOwnOneIsKept() throws IOException {
        var first = start("1-1");
        var old = first.copyForLoad(write("A", 1));
        var stray = Files.write(loads.resolve("stray.jar"), new byte[3]);
        var second = restart(first, "2-2");
        assertFalse(Files.exists(old));
        assertFalse(Files.exists(old.getParent()));
        assertFalse(Files.exists(stray));
        var copy = second.copyForLoad(plugins.resolve("A.jar"));
        assertEquals(loads.resolve("2-2"), copy.getParent());
        restart(second, "2-2");
        assertTrue(Files.exists(copy), "the own session is not touched");
        assertTrue(Files.exists(sidecar(copy)));
        assertEquals(List.of(), console);
    }

    @Test
    void aReEnabledStoreKeepsTheCopiesAndTheirOriginsAndCountsThemAsInUse() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        var copy = first.copyForLoad(jar);
        first.recordEnabled(A, copy);
        var second = restart(first, "1-1");
        assertTrue(Files.exists(copy));
        assertEquals(jar.toAbsolutePath().normalize(), second.origin(info(copy)));
        assertFalse(second.deleteLoadCopy(copy), "no plugin was recorded with another jar yet");
        assertTrue(Files.exists(copy));
        second.recordEnabled(A, copy);
        assertFalse(second.deleteLoadCopy(copy));
        second.recordEnabled(A, jar);
        assertTrue(second.deleteLoadCopy(copy));
        assertFalse(Files.exists(copy));
        assertFalse(Files.exists(sidecar(copy)));
    }

    @Test
    void aCopyThatWasLeftWithoutItsPluginIsFreedWhenAPluginIsRecordedWithItsOrigin() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        var copy = first.copyForLoad(jar);
        var second = restart(first, "1-1");
        assertFalse(second.deleteLoadCopy(copy));
        second.recordEnabled(A, jar);
        assertTrue(second.deleteLoadCopy(copy));
    }

    @Test
    void releasingACopyForgetsTheUseAndDeletesIt() throws IOException {
        var store = start("1-1");
        var jar = write("A", 1);
        var copy = store.copyForLoad(jar);
        store.recordEnabled(A, copy);
        assertFalse(store.deleteLoadCopy(copy));
        assertTrue(store.releaseLoadCopy(copy));
        assertFalse(Files.exists(copy));
        assertFalse(Files.exists(sidecar(copy)));
        assertTrue(store.releaseLoadCopy(copy), "a copy that is gone stays gone");
    }

    @Test
    void aPluginThatRanFromACopyIsLinkedToTheJarInPluginsAfterARestart() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        var copy = first.copyForLoad(jar);
        first.recordEnabled(A, copy);
        var stored = first.captureRunning(info(copy)).stored().orElseThrow();
        assertEquals(Hashes.sha256(jar), stored.sha256());
        assertEquals(jar.toAbsolutePath().normalize(), stored.origin());
        assertEquals(stored, first.running(A).orElseThrow(), "linked while it runs");
        var second = restart(first, "2-2");
        second.recordEnabled(A, jar);
        assertEquals(stored.sha256(), second.running(A).orElseThrow().sha256(), "the stamp of the origin decides");
        assertTrue(second.missing(A).isEmpty());
    }

    @Test
    void aJarThatChangedAfterTheCopyIsNotLinkedToTheOldBytes() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        var copy = first.copyForLoad(jar);
        first.recordEnabled(A, copy);
        var stored = first.captureRunning(info(copy)).stored().orElseThrow();
        Files.write(jar, new byte[2001]);
        var second = restart(first, "2-2");
        second.recordEnabled(A, jar);
        assertTrue(second.running(A).isEmpty(), "plugins/ holds other bytes than the copy that ran");
        assertTrue(Files.exists(stored.path()));
    }

    @Test
    void aCopyOfAStoredJarIsNeverLinkedToTheNewJarThatStaysInPlugins() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        first.recordEnabled(A, jar);
        var v1 = first.captureRunning(info(jar)).stored().orElseThrow();
        write("A", 2);
        var copy = first.copyForLoad(v1);
        first.recordEnabled(A, copy);
        var back = first.captureRunning(info(copy)).stored().orElseThrow();
        assertEquals(v1.sha256(), back.sha256());
        assertEquals(v1.sha256(), first.running(A).orElseThrow().sha256(), "linked while it runs");
        var second = restart(first, "2-2");
        second.recordEnabled(A, jar);
        assertTrue(second.running(A).isEmpty(), "after a restart the new jar runs, not the stored one");
    }

    @Test
    void afterAReEnableTheLinkIsNeverWrongAndACaptureRestoresIt() throws IOException {
        var first = start("1-1");
        var jar = write("A", 1);
        var copy = first.copyForLoad(jar);
        // a copy may keep the times of its origin (Windows): make the two stamps differ on every system
        Files.setLastModifiedTime(copy, java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
        first.recordEnabled(A, copy);
        var stored = first.captureRunning(info(copy)).stored().orElseThrow();
        var second = restart(first, "1-1");
        second.recordEnabled(A, copy);
        assertTrue(second.running(A).isEmpty(), "the stamp taken at the copy is not known any more");
        var again = second.captureRunning(info(copy)).stored().orElseThrow();
        assertEquals(stored.sha256(), again.sha256());
        assertEquals(jar.toAbsolutePath().normalize(), again.origin());
        assertEquals(stored.sha256(), second.running(A).orElseThrow().sha256());
    }

    @Test
    void aCopyThatCannotBeDeletedIsCountedOnceAndRetriedAtThePrune() throws IOException {
        var store = start("1-1");
        var copy = store.copyForLoad(write("A", 1));
        Files.delete(copy);
        var blocker = Files.write(Files.createDirectories(copy).resolve("open"), new byte[1]);
        assertFalse(store.deleteLoadCopy(copy));
        assertFalse(store.deleteLoadCopy(copy));
        assertEquals(1, console.stream().filter(r -> r.key() == MessageKey.STORE_FAILED).count());
        Files.delete(blocker);
        store.prune();
        assertFalse(Files.exists(copy));
        assertFalse(Files.exists(sidecar(copy)));
        assertEquals(1, console.stream().filter(r -> r.key() == MessageKey.STORE_FAILED).count());
    }
}
