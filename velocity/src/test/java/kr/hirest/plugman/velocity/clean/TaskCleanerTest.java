package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scheduler tasks on the real {@code VelocityScheduler}. */
class TaskCleanerTest extends CleanerTest {
    private TaskCleaner cleaner;

    @BeforeEach
    void cleaner() {
        cleaner = new TaskCleaner(world.internals, world.scheduler);
    }

    private void awaitTicks(ProxyWorld.Loaded plugin, int atLeast) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (world.number(plugin, "ticks") < atLeast && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(world.number(plugin, "ticks") >= atLeast, "the repeating task runs");
    }

    @Test
    void delayedRepeatingAndRunningTasksAreAllStoppedAndOthersKeepRunning() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        world.call(target, "repeat");
        world.call(target, "later");
        world.call(target, "long");
        world.call(other, "repeat");
        assertTrue(((CountDownLatch) world.field(target, "longTaskStarted")).await(60, TimeUnit.SECONDS));
        awaitTicks(target, 2);
        assertEquals(3, cleaner.remaining(target(target)));

        var log = ProxyWorld.log();
        var found = cleaner.clean(target(target), log);

        assertEquals(3, found);
        assertEquals(0, cleaner.remaining(target(target)));
        assertEquals(List.of(new CleanCount("tasks", 3)), log.counts());
        assertEquals(List.of(), log.residues());
        assertTrue(((java.util.concurrent.atomic.AtomicBoolean) world.field(target, "longTaskInterrupted")).get()
            || await(() -> ((java.util.concurrent.atomic.AtomicBoolean) world.field(target, "longTaskInterrupted")).get()), "the running task was interrupted");
        var settled = world.number(target, "ticks");
        Thread.sleep(150);
        assertEquals(settled, world.number(target, "ticks"), "the repeating task of the target runs no more");
        var otherBefore = world.number(other, "ticks");
        awaitTicks(other, otherBefore + 2);
        assertEquals(1, cleaner.remaining(target(other)), "the other plugin's task is untouched");
    }

    @Test
    void aSecondCleanFindsNothing() throws Exception {
        var target = world.load("target");
        world.call(target, "later");
        var log = ProxyWorld.log();
        assertEquals(1, cleaner.clean(target(target), log));
        assertEquals(0, cleaner.clean(target(target), log));
        assertEquals(List.of(new CleanCount("tasks", 1)), log.counts());
    }

    @Test
    void tasksScheduledWhileTheCleanerRanAreCancelledByTheNextPass() throws Exception {
        var target = world.load("target");
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var scheduled = new AtomicInteger();
        var scheduling = Thread.ofPlatform().daemon().start(() -> {
            while (!stop.get() && scheduled.get() < 400) {
                try {
                    world.call(target, "later");
                    scheduled.incrementAndGet();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        Thread.sleep(5);
        cleaner.clean(target(target), ProxyWorld.log());
        stop.set(true);
        scheduling.join(10_000);

        cleaner.clean(target(target), ProxyWorld.log());
        assertEquals(0, cleaner.remaining(target(target)), "a task scheduled while the first pass ran is cancelled by the next pass");
    }

    private static boolean await(java.util.concurrent.Callable<Boolean> condition) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            if (condition.call()) return true;
            Thread.sleep(5);
        }
        return false;
    }
}
