package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The jar store findings of the re-check of C3 (10b): N2, N7, the reason that {@code missing} returns, and the origin
 * that follows an update which stayed.
 */
class RecheckStoreTest {
    private static final PluginId A = new PluginId("A");

    @TempDir
    Path root;
    private final List<Reason> console = new CopyOnWriteArrayList<>();
    private final List<JarStore> opened = new ArrayList<>();
    private Path plugins;
    private Path data;
    private Path jars;

    @BeforeEach
    void setUp() throws IOException {
        plugins = Files.createDirectories(root.resolve("plugins"));
        data = plugins.resolve("PlugManX");
        jars = data.resolve("jars");
    }

    @AfterEach
    void close() {
        opened.forEach(JarStore::close);
    }

    private JarStore open(InstantSource clock) {
        var made = new JarStore(data, new Messages(data, clock, reason -> {
        }), () -> new ConfigValues.JarStore(100, 10, 2), clock, console::add, JarStamp::read, () -> {
        }).lockWait(Duration.ofMillis(300));
        opened.add(made);
        return made;
    }

    private JarStore open() {
        return open(InstantSource.system());
    }

    private Path write(String name, int seed) throws IOException {
        var bytes = new byte[2000];
        new Random(seed).nextBytes(bytes);
        return Files.write(plugins.resolve(name + ".jar"), bytes);
    }

    private static PluginInfo info(Path jar) {
        return new PluginInfo(A, "1", PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", jar, Set.of(), Set.of(), Set.of(),
            Set.of(), List.of());
    }

    @Test
    void aStoreThatWasClosedBeforeItsStartRanNeverHoldsTheFolder() throws IOException {
        var closed = open();
        closed.close();
        closed.start();
        var next = open();
        next.start();
        var jar = write("A", 1);
        next.recordEnabled(A, jar);
        assertTrue(next.captureRunning(info(jar)).stored().isPresent(), "the next store must own the folder");
        assertTrue(console.stream().noneMatch(r -> r.key() == MessageKey.STORE_FAILED), console.toString());
    }

    @Test
    void closeNeverWaitsForAStartThatIsStillTryingToTakeTheFolder() throws Exception {
        var owner = open();
        owner.start();
        var waiting = open().lockWait(Duration.ofSeconds(5));
        var pool = Executors.newSingleThreadExecutor();
        try {
            var started = pool.submit(waiting::start);
            Thread.sleep(300);
            assertTimeoutPreemptively(Duration.ofSeconds(60), waiting::close);
            started.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void anIndexThatCannotBeReadOrMovedAsideIsNeverReplaced() throws IOException {
        Files.createDirectories(jars);
        var file = Files.writeString(jars.resolve("index.json"), "{ not json");
        var index = new StoreIndex(jars, InstantSource.system(), console::add, (from, to) -> {
            throw new IOException("cannot move " + from);
        });
        index.load();
        assertFalse(index.writable());
        assertEquals("{ not json", Files.readString(file));
        assertTrue(console.stream().anyMatch(r -> r.key() == MessageKey.STORE_FAILED));
        var movable = new StoreIndex(jars, InstantSource.system(), console::add);
        movable.load();
        assertTrue(movable.writable(), "a damaged index that can be moved aside is still repaired");
        assertFalse(Files.readString(file).contains("not json"));
    }

    @Test
    void missingReturnsOnlyTheCauseBecausethePlannerWrapsIt() {
        var store = open();
        store.start();
        var why = store.missing(A).orElseThrow();
        assertEquals(MessageKey.REASON_NOT_CAPTURED, why.key());
        assertEquals(List.of(), why.args());
        assertEquals(why, new StoreFacts(store).missing(A).orElseThrow());
    }

    @Test
    void rebasingMovesTheOriginOfTheIndexAndOfTheRunningCopy() throws IOException {
        var store = open();
        store.start();
        var jar = write("A", 1);
        store.recordEnabled(A, jar);
        var stored = store.captureRunning(info(jar)).stored().orElseThrow();
        var copy = store.copyForLoad(stored);
        store.recordEnabled(A, copy);
        store.captureRunning(info(copy));
        var moved = plugins.resolve("A-2.jar");
        store.rebase(A, moved);
        assertEquals(moved.toAbsolutePath().normalize(), store.origin(info(copy)));
        assertEquals(moved.toAbsolutePath().normalize(), store.running(A).orElseThrow().origin());
    }
}
