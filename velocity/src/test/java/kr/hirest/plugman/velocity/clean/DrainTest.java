package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.testkit.Fixtures;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The wait for handlers that still run, and which threads count as the target's. */
class DrainTest extends CleanerTest {
    @org.junit.jupiter.api.AfterEach
    void theBusyThreadsAreGone() throws InterruptedException {
        var end = System.nanoTime() + 30_000_000_000L;
        while (System.nanoTime() < end && Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().startsWith("tp-busy"))) Thread.sleep(5);
    }

    private static List<String> names() throws Exception {
        return ClassIndex.namesIn(Fixtures.classes());
    }

    @Test
    void aThreadInsideACodeOnlyTheTargetHasIsReported() throws Exception {
        var a = world.load("pa");
        world.call(a, "busy");
        var log = ProxyWorld.log();

        var found = new Drain(Duration.ofMillis(20), Duration.ofMillis(120)).await(target(a), Drain.uniqueNames(names(), List.of()), false, log);

        assertEquals(1, found);
        assertTrue(log.residues().getFirst().startsWith("residue.thread[tp-busy-pa, tp.Main."), log.residues().toString());
        world.call(a, "stopBusy");
    }

    @Test
    void namesThatAnotherPluginAlsoHasPointAtNobody() throws Exception {
        var a = world.load("pa");
        world.call(a, "busy");
        var log = ProxyWorld.log();
        var unique = Drain.uniqueNames(names(), List.of(names()));
        assertEquals(Set.of(), unique);

        assertEquals(0, new Drain(Duration.ofMillis(20), Duration.ofMillis(120)).await(target(a), unique, false, log));
        assertEquals(List.of(), log.residues());
        world.call(a, "stopBusy");
    }

    @Test
    void onlyThreadsThatPointAtTheTargetGetTheirStacksRead() throws Exception {
        var a = world.load("pa");
        world.call(a, "busy");
        world.call(a, "busyAnon");
        var idle = new java.util.ArrayList<Thread>();
        for (var i = 0; i < 400; i++) {
            idle.add(Thread.ofPlatform().daemon().name("idle-" + i).start(() -> {
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        try {
            var drain = new Drain(Duration.ZERO, Duration.ZERO);
            var names = Drain.uniqueNames(names(), List.of());
            var found = 0;
            var candidates = new long[15];
            var everything = new long[15];
            for (var round = -3; round < 15; round++) {
                var started = System.nanoTime();
                found = drain.await(target(a), names, false, ProxyWorld.log());
                var middle = System.nanoTime();
                var all = Thread.getAllStackTraces().size();
                var ended = System.nanoTime();
                if (round >= 0) {
                    candidates[round] = (middle - started) / 1000;
                    everything[round] = (ended - middle) / 1000;
                }
                assertTrue(all > 400);
            }
            java.util.Arrays.sort(candidates);
            java.util.Arrays.sort(everything);
            System.out.println("DRAIN sampling with about 415 threads, median of 15 runs: candidates only " + candidates[7] + " us (" + drain.lastSampled()
                + " stacks read), every thread " + everything[7] + " us");
            assertEquals(2, found, "the thread named after the plugin and the thread with its context class loader");
            assertTrue(drain.lastSampled() < 20, "stacks were read of " + drain.lastSampled() + " threads");
        } finally {
            idle.forEach(Thread::interrupt);
            world.call(a, "stopBusy");
        }
    }

    /** Samples until {@code expected} threads are seen: a thread that was just started needs a moment to be inside the plugin. */
    private int sampled(int expected, CleanTarget target) throws Exception {
        var names = Drain.uniqueNames(names(), List.of());
        var deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            var found = new Drain(Duration.ZERO, Duration.ZERO).await(target, names, false, ProxyWorld.log());
            if (found == expected || System.nanoTime() > deadline) return found;
            Thread.sleep(5);
        }
    }

    @Test
    void aHandlerThatRunsOnTheThreadOfAnotherPluginsExecutorIsSeen() throws Exception {
        var a = world.load("pa");
        world.call(a, "busyNamed", "Other - Task Executor #1");
        try {
            assertEquals(1, sampled(1, target(a)));
        } finally {
            world.call(a, "stopBusy");
        }
    }

    /** A thread whose context class loader cannot be read. */
    private static final class Hostile extends Thread {
        Hostile() {
            super("hostile");
            setDaemon(true);
        }

        @Override
        public ClassLoader getContextClassLoader() {
            throw new IllegalStateException("no loader");
        }

        @Override
        public void run() {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void aThreadWhoseContextLoaderCannotBeReadDoesNotEndTheSample() throws Exception {
        var a = world.load("pa");
        var hostile = new Hostile();
        hostile.start();
        world.call(a, "busy");
        try {
            assertEquals(1, sampled(1, target(a)));
        } finally {
            hostile.interrupt();
            world.call(a, "stopBusy");
        }
    }

    @Test
    void aThreadThatHasEndedIsNotReported() throws Exception {
        var a = world.load("pa");
        world.call(a, "busy");
        world.call(a, "stopBusy");
        var deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        while (Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.isAlive() && t.getName().equals("tp-busy-pa")) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(0, sampled(0, target(a)));
    }

    @Test
    void aPluginOnTheLoginPathWaitsLonger() throws Exception {
        var a = world.load("pa");
        var drain = new Drain(Duration.ofMillis(10), Duration.ofMillis(300));
        var start = System.nanoTime();
        drain.await(target(a), Set.of(), false, ProxyWorld.log());
        var normal = Duration.ofNanos(System.nanoTime() - start);
        start = System.nanoTime();
        drain.await(target(a), Set.of(), true, ProxyWorld.log());
        var login = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(normal.toMillis() >= 10, normal.toString());
        assertTrue(login.toMillis() >= 300, login.toString());
    }
}
