package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The deep probe as a whole: its thread, its future, the stacks, the links, and what it must not do. */
class DeepSearchTest {
    private static final String PARKER = Owned.Parker.class.getName();

    private static class View implements ProxyView {
        final List<Thread> threads = new ArrayList<>();
        final Map<String, ClassLoader> loaders = new TreeMap<>();
        final List<WalkRoot> roots = new ArrayList<>();

        @Override
        public List<Thread> threads() {
            return threads;
        }

        @Override
        public Map<String, ClassLoader> pluginLoaders() {
            return loaders;
        }

        @Override
        public List<WalkRoot> walkRoots() {
            return roots;
        }
    }

    private final OwnedWorld world = new OwnedWorld();
    private final View view = new View();
    private final List<Thread> started = new ArrayList<>();

    @BeforeEach
    void reset() {
        Graph.Flags.HOSTILE_CALLS.set(0);
    }

    @AfterEach
    void stop() throws InterruptedException {
        for (var thread : started) {
            thread.interrupt();
            thread.join(60_000);
        }
    }

    private static DeepSearch search(ProxyView view, LoadedClasses loaded) {
        return new DeepSearch(view, WalkSettings.standard(), System::nanoTime, loaded);
    }

    private List<Holder> deep(UnloadTicket ticket) throws Exception {
        return search(view, FieldGuard.NOTHING).look(ticket, Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
    }

    private Thread parked(Thread thread) {
        thread.setDaemon(true);
        thread.start();
        started.add(thread);
        var end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < end) Thread.onSpinWait();
        return thread;
    }

    @Test
    void aPlainThreadThatRunsCodeOfThePluginIsNamed() throws Exception {
        view.threads.add(parked(new Thread((Runnable) world.make(Owned.Parker.class), "forever")));
        view.threads.add(parked(new Thread(java.util.concurrent.locks.LockSupport::park, "unrelated")));
        var found = deep(world.ticket()).stream().filter(holder -> holder.where().startsWith("thread ")).toList();
        assertEquals(List.of(new Holder("thread forever", "runs " + PARKER + ".run", true)), found);
        view.loaders.put("target", new IsolatedLoader());
        assertFalse(deep(world.ticket()).getFirst().certain(), "the thread may belong to the new instance");
    }

    @Test
    void aFrameOfAnotherLoaderDoesNotCountAndAForeignThreadClassIsNotAsked() throws Exception {
        var other = new NamedLoader("other-plugin", Owned.Parker.class);
        view.threads.add(parked(new Thread((Runnable) other.instance(Owned.Parker.class), "elsewhere")));
        view.threads.add(parked((Thread) new IsolatedLoader(Owned.Foreign.class).instance(Owned.Foreign.class)));
        var holders = deep(world.ticket());
        assertTrue(holders.stream().noneMatch(holder -> holder.where().startsWith("thread ")), holders.toString());
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get());
        Reference.reachabilityFence(other);
    }

    @Test
    void aPluginThatUsesAClassOfTheOldOneIsAHolder() throws Exception {
        var user = new IsolatedLoader();
        view.loaders.put("user", user);
        view.loaders.put("other", new IsolatedLoader());
        var owned = world.make(Owned.Runner.class).getClass();
        LoadedClasses loaded = (loader, name) -> loader == user && name.equals(owned.getName()) ? owned : null;
        var holders = search(view, loaded).look(world.ticket(), Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS);
        assertEquals(List.of(new Holder("plugin user", "uses the old plugin's class " + owned.getName(), true)), holders);
        LoadedClasses copies = (loader, name) -> loader == user && name.equals(owned.getName()) ? Owned.Runner.class : null;
        assertFalse(search(view, copies).look(world.ticket(), Duration.ofSeconds(20)).get(60, TimeUnit.SECONDS).getFirst().certain(), "a class of the same name");
    }

    @Test
    void aFieldOfAnotherPluginIsFoundWithItsPath() throws Exception {
        view.roots.add(new WalkRoot("plugin B", new Graph.Box(new Graph.Box(world.make(Owned.Runner.class))), WalkRoot.UNLIMITED));
        var holders = deep(world.ticket());
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("plugin B", holders.getFirst().where());
        assertTrue(holders.getFirst().certain());
        assertTrue(holders.getFirst().detail().endsWith(Owned.Runner.class.getName()), holders.toString());
    }

    @Test
    void withoutAJarTheNamesAreNotCheckedAndTheWalkStillRuns() throws Exception {
        view.roots.add(new WalkRoot("plugin B", new Graph.Box(world.make(Owned.Runner.class)), WalkRoot.UNLIMITED));
        var holders = deep(OwnedWorld.ticket(Path.of("no-such-plugin.jar"), world.loader));
        assertTrue(holders.getFirst().detail().startsWith("not checked: thread stacks"), holders.toString());
        assertEquals("plugin B", holders.getLast().where());
    }

    @Test
    void itRunsOnAThreadOfItsOwnAtTheLowestPriorityThatEnds() throws Exception {
        var seen = new AtomicReference<Thread>();
        var asking = new View() {
            @Override
            public List<WalkRoot> walkRoots() {
                seen.set(Thread.currentThread());
                return List.of();
            }
        };
        search(asking, FieldGuard.NOTHING).look(world.ticket(), Duration.ofSeconds(5)).get(60, TimeUnit.SECONDS);
        assertEquals(DeepSearch.THREAD_NAME, seen.get().getName());
        assertEquals(Thread.MIN_PRIORITY, seen.get().getPriority());
        assertTrue(seen.get().isDaemon());
        seen.get().join(60_000);
        assertFalse(seen.get().isAlive());
    }

    @Test
    void cancellingStopsTheThread() throws Exception {
        var settings = new WalkSettings(5_000_000, Duration.ofSeconds(60), 100_000, 2_000_000L, 2_000_000L, Set.of());
        var first = new Graph.Node();
        var node = first;
        for (var i = 0; i < 1_000_000; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        var thread = new AtomicReference<Thread>();
        var long1 = first;
        var asking = new View() {
            @Override
            public List<WalkRoot> walkRoots() {
                thread.set(Thread.currentThread());
                return List.of(new WalkRoot("plugin B", long1, WalkRoot.UNLIMITED));
            }
        };
        var future = new DeepSearch(asking, settings, System::nanoTime, FieldGuard.NOTHING).look(world.ticket(), Duration.ofSeconds(60));
        while (thread.get() == null) Thread.sleep(1);
        assertTrue(future.cancel(true));
        thread.get().join(60_000);
        assertFalse(thread.get().isAlive());
        assertThrows(CancellationException.class, () -> future.get(60, TimeUnit.SECONDS));
    }

    @Test
    void aFailureCompletesTheFutureAndAGoneLoaderNeedsNoWork() throws Exception {
        var broken = new View() {
            @Override
            public List<WalkRoot> walkRoots() {
                throw new IllegalStateException("no roots");
            }
        };
        var failure = assertThrows(ExecutionException.class, () -> search(broken, FieldGuard.NOTHING).look(world.ticket(), Duration.ofSeconds(5)).get(60, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof IllegalStateException);
        var gone = new UnloadTicket(new kr.hirest.plugman.core.model.PluginId("target"), "1.0", Path.of("t.jar"),
            List.of(new java.lang.ref.WeakReference<>(null)), List.of(), List.of());
        assertEquals(List.of(), search(broken, FieldGuard.NOTHING).look(gone, Duration.ofSeconds(5)).get(60, TimeUnit.SECONDS));
    }

    @Test
    void everyTextHasAKeyWithTheSameNumberOfArguments() {
        for (var text : HolderText.values()) {
            for (var part : text.fragment() ? List.of("") : List.of("_WHERE", "_DETAIL")) MessageKey.valueOf("HOLDER_" + text.name() + part);
        }
        HolderText.catalogue(new HolderTexts(reason -> reason.key().path() + reason.args()));
        try {
            assertEquals(new Holder("holder.linked.where[a]", "holder.linked.detail[b.C]", true), HolderText.LINKED.holder(true, "a", "b.C"));
            assertEquals("holder.walk-not-found.detail[1, 2, holder.blind-spots-proxy[]]",
                HolderText.WALK_NOT_FOUND.holder(false, 1, 2, HolderText.BLIND_SPOTS_PROXY).detail());
        } finally {
            HolderText.catalogue(null);
        }
    }
}
