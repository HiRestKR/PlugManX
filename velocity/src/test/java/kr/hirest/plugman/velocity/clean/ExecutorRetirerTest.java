package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The plugin executor of the real {@code VelocityPluginContainer}. */
class ExecutorRetirerTest extends CleanerTest {
    private ExecutorRetirer retirer;

    @BeforeEach
    void retirer() {
        retirer = new ExecutorRetirer(world.internals, world.plugins, Duration.ofSeconds(5));
    }

    private static boolean ownThreads(String id) {
        for (var thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && thread.getName().startsWith(id + " - Task Executor")) return true;
        }
        return false;
    }

    @Test
    void theContainerHandsOutTheProxysPoolAndTheOldOneEnds() throws Exception {
        var target = world.load("target");
        var old = target.container().getExecutorService();
        old.submit(() -> { }).get(60, TimeUnit.SECONDS);
        var virtualPool = world.virtual.getExecutorService();
        assertNotSame(virtualPool, old);

        var log = ProxyWorld.log();
        assertTrue(retirer.retire(target(target), log));

        assertTrue(old.isTerminated());
        assertTrue(target.container().getExecutorService() instanceof ProxyPool);
        assertFalse(virtualPool.isShutdown());
        assertEquals(List.of(new CleanCount("executors", 1)), log.counts());
        assertFalse(ownThreads("target"));
    }

    @Test
    void aSecondCallLeavesTheProxysPoolAlone() throws Exception {
        var target = world.load("target");
        target.container().getExecutorService().submit(() -> { }).get(60, TimeUnit.SECONDS);
        var log = ProxyWorld.log();
        retirer.retire(target(target), log);

        assertTrue(retirer.retire(target(target), log));

        assertFalse(world.virtual.getExecutorService().isShutdown(), "the virtual plugin's pool must never be shut down");
        assertEquals(List.of(new CleanCount("executors", 1)), log.counts());
        assertFalse(retirer.holdsOwnPool(target(target)));
    }

    @Test
    void aPoolThatWasNeverCreatedIsNeverCreatedLater() throws Exception {
        var target = world.load("target");
        assertFalse(target.container().getClass().getMethod("hasExecutorService").invoke(target.container()) == Boolean.TRUE);

        assertTrue(retirer.retire(target(target), ProxyWorld.log()));

        assertTrue(target.container().getExecutorService() instanceof ProxyPool);
        assertFalse(ownThreads("target"));
    }

    @Test
    void shutdownNeverInterruptsWorkThatIsRunning() throws Exception {
        var target = world.load("target");
        var started = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        var finished = new AtomicBoolean();
        target.container().getExecutorService().execute(() -> {
            started.countDown();
            try {
                Thread.sleep(300);
                finished.set(true);
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
        });
        assertTrue(started.await(60, TimeUnit.SECONDS));

        assertTrue(retirer.retire(target(target), ProxyWorld.log()));

        assertTrue(finished.get());
        assertFalse(interrupted.get());
    }

    @Test
    void holdersOfTheOldReferenceAreRejectedAndNewReadersNeverMakeANewPool() throws Exception {
        var target = world.load("target");
        var old = target.container().getExecutorService();
        old.submit(() -> { }).get(60, TimeUnit.SECONDS);
        var stop = new AtomicBoolean();
        var accepted = new AtomicInteger();
        var rejected = new AtomicInteger();
        var reads = new AtomicInteger();
        var threads = new java.util.ArrayList<Thread>();
        for (var i = 0; i < 2; i++) {
            threads.add(Thread.ofPlatform().daemon().start(() -> {
                while (!stop.get()) {
                    try {
                        old.execute(() -> { });
                        accepted.incrementAndGet();
                    } catch (java.util.concurrent.RejectedExecutionException shutDown) {
                        rejected.incrementAndGet();
                    }
                }
            }));
            threads.add(Thread.ofPlatform().daemon().start(() -> {
                while (!stop.get()) {
                    target.container().getExecutorService();
                    reads.incrementAndGet();
                }
            }));
        }
        while (accepted.get() < 100 || reads.get() < 1000) Thread.sleep(1);

        assertTrue(retirer.retire(target(target), ProxyWorld.log()));
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (rejected.get() == 0 && System.nanoTime() < deadline) Thread.sleep(1);
        stop.set(true);
        for (var thread : threads) thread.join(60_000);

        assertTrue(rejected.get() > 0, "a reference that was read before the swap is the old pool and is rejected after its shutdown");
        assertTrue(target.container().getExecutorService() instanceof ProxyPool);
        assertFalse(retirer.holdsOwnPool(target(target)));
        assertFalse(ownThreads("target"), "no second pool of the target");
    }

    @Test
    void containersThatStayRegisteredWithTheProxyPoolDoNotHoldUpTheSchedulersShutdown() throws Exception {
        var target = world.load("target");
        var disabled = world.load("disabled");
        target.container().getExecutorService().submit(() -> { }).get(60, TimeUnit.SECONDS);
        assertTrue(retirer.retire(target(target), ProxyWorld.log()));
        retirer.useProxyPool(disabled.container());
        assertTrue(disabled.container().getExecutorService() instanceof ProxyPool);

        // the proxy's own stop calls shutdown() and awaitTermination(10 s) on the pool of every registered container
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(60),
            () -> world.scheduler.getClass().getMethod("shutdown").invoke(world.scheduler));
    }

    @Test
    void eachDeadContainerHasItsOwnWrapperSoOneShutdownDoesNotShowInTheOthers() throws Exception {
        var a = world.load("a");
        var b = world.load("b");
        assertTrue(retirer.retire(target(a), ProxyWorld.log()));
        assertTrue(retirer.retire(target(b), ProxyWorld.log()));

        a.container().getExecutorService().shutdown();

        assertTrue(a.container().getExecutorService().isShutdown());
        assertFalse(b.container().getExecutorService().isShutdown());
        org.junit.jupiter.api.Assertions.assertNotSame(a.container().getExecutorService(), b.container().getExecutorService());
    }

    @Test
    void aLateShutdownByTheDeadPluginCannotKillTheProxysPool() throws Exception {
        var target = world.load("target");
        target.container().getExecutorService().submit(() -> { }).get(60, TimeUnit.SECONDS);
        assertTrue(retirer.retire(target(target), ProxyWorld.log()));
        var pool = target.container().getExecutorService();

        pool.shutdown();
        assertTrue(pool.shutdownNow().isEmpty());
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(60), pool::close);

        assertFalse(world.virtual.getExecutorService().isShutdown(), "the proxy's shared pool is still alive");
        assertEquals(7, world.virtual.getExecutorService().submit(() -> 7).get(60, TimeUnit.SECONDS));
        assertEquals(8, target.container().getExecutorService().submit(() -> 8).get(60, TimeUnit.SECONDS), "work of the dead plugin still runs");
        assertTrue(retirer.retire(target(target), ProxyWorld.log()), "a second retire changes nothing");
        assertFalse(retirer.holdsOwnPool(target(target)));
    }
}
