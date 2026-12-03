package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.paper.check.Internals;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link PaperLeakProbe#deep}: its thread, its future, the first sight of a ticket, and the start-up preload. */
class DeepProbeTest {
    private final OwnedWorld world = new OwnedWorld();

    private static boolean walkThreadAlive() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().equals(DeepSearch.THREAD_NAME));
    }

    private static void awaitNoWalkThread() throws InterruptedException {
        var end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (walkThreadAlive() && System.nanoTime() < end) Thread.sleep(10);
        assertFalse(walkThreadAlive(), "a walk thread is still running");
    }

    @Test
    void theWalkRunsOnAThreadOfItsOwnAtTheLowestPriorityAndEndsWithTheFuture() throws Exception {
        var seen = new AtomicReference<Thread>();
        var loader = new AtomicReference<ClassLoader>();
        var view = new TestView() {
            @Override
            public List<WalkRoot> walkRoots() {
                seen.set(Thread.currentThread());
                loader.set(Thread.currentThread().getContextClassLoader());
                return List.of(new WalkRoot("plugin B", new Graph.Box(world.make(Owned.Runner.class)), WalkRoot.UNLIMITED));
            }
        };
        var holders = new PaperLeakProbe(view).deep(world.ticket(), Duration.ofSeconds(10)).get(60, TimeUnit.SECONDS);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("plugin B", holders.getFirst().where());
        var thread = seen.get();
        assertNotSame(Thread.currentThread(), thread);
        assertEquals(DeepSearch.THREAD_NAME, thread.getName());
        assertEquals(Thread.MIN_PRIORITY, thread.getPriority());
        assertTrue(thread.isDaemon());
        assertEquals(DeepSearch.class.getClassLoader(), loader.get());
        thread.join(60_000);
        assertFalse(thread.isAlive());
    }

    @Test
    void cancellingTheFutureStopsTheWalkThread() throws Exception {
        var settings = new WalkSettings(5_000_000, Duration.ofSeconds(60), 100_000, 2_000_000L, 2_000_000L, Set.of());
        var first = new Graph.Node();
        var node = first;
        for (var i = 0; i < 1_500_000; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        var view = new TestView();
        view.walkRoots.add(new WalkRoot("plugin B", first, WalkRoot.UNLIMITED));
        var probe = new PaperLeakProbe(view, System::nanoTime, Duration.ofMillis(2), InstantSource.system(), settings);
        var future = probe.deep(world.ticket(), Duration.ofSeconds(60));
        var started = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!walkThreadAlive() && System.nanoTime() < started) Thread.sleep(5);
        assertTrue(walkThreadAlive());
        assertTrue(future.cancel(true));
        awaitNoWalkThread();
        assertThrows(CancellationException.class, () -> future.get(60, TimeUnit.SECONDS));
    }

    @Test
    void aFailureOfTheWalkCompletesTheFutureExceptionally() {
        var view = new TestView() {
            @Override
            public List<WalkRoot> walkRoots() {
                throw new IllegalStateException("no roots");
            }
        };
        var failure = assertThrows(ExecutionException.class, () -> new PaperLeakProbe(view).deep(world.ticket(), Duration.ofSeconds(5)).get(60, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof IllegalStateException);
    }

    @Test
    void aTicketWhoseLoadersAreGoneNeedsNoWalk() throws Exception {
        var gone = new UnloadTicket(new PluginId("Target"), "1.0", Path.of("t.jar"), List.of(new WeakReference<>(null)), List.of(), List.of());
        assertEquals(List.of(), new PaperLeakProbe(new TestView()).deep(gone, Duration.ofSeconds(5)).get(60, TimeUnit.SECONDS));
    }

    @Test
    void theTransientHoldersAreHiddenForSixtySecondsFromTheFirstSightOfTheTicket() throws Exception {
        var now = new Instant[]{Instant.parse("2026-12-01T00:00:00Z")};
        var settings = WalkSettings.standard().withTransients(Set.of(Graph.Scheduler.class.getName() + "#head"));
        var view = new TestView();
        var scheduler = new Graph.Scheduler();
        scheduler.head = world.make(Owned.Runner.class);
        view.walkRoots.add(new WalkRoot("plugin B", scheduler, WalkRoot.UNLIMITED));
        var probe = new PaperLeakProbe(view, System::nanoTime, Duration.ofMillis(2), () -> now[0], settings);
        var ticket = world.ticket();
        probe.cheap(ticket);
        assertTrue(probe.deep(ticket, Duration.ofSeconds(10)).get(60, TimeUnit.SECONDS).getFirst().detail().startsWith("holder not found"));
        now[0] = now[0].plusSeconds(59);
        assertTrue(probe.deep(ticket, Duration.ofSeconds(10)).get(60, TimeUnit.SECONDS).getFirst().detail().startsWith("holder not found"));
        now[0] = now[0].plusSeconds(2);
        var found = probe.deep(ticket, Duration.ofSeconds(10)).get(60, TimeUnit.SECONDS);
        assertTrue(found.getFirst().certain(), found.toString());
        var other = world.ticket();
        assertTrue(probe.deep(other, Duration.ofSeconds(10)).get(60, TimeUnit.SECONDS).getFirst().detail().startsWith("holder not found"), "a new ticket is young again");
    }

    @Test
    void thePreloadThreadLoadsTheProbeWithoutFailure() throws Exception {
        var failure = new AtomicReference<Throwable>();
        var thread = Preload.start((t, e) -> failure.set(e));
        thread.join(20_000);
        assertFalse(thread.isAlive());
        assertEquals(null, failure.get());
        assertNotNull(PaperLeakProbe.create(Internals.resolve()));
    }
}
