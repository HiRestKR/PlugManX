package kr.hirest.plugman.velocity.platform;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityTasksTest {
    private final List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
    private final VelocityTasks tasks = new VelocityTasks(failures::add);

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(60, TimeUnit.SECONDS), "timed out");
    }

    @Test
    void mainRunsOnTheDaemonEngineThreadAndNeverInline() throws Exception {
        var done = new CountDownLatch(1);
        var seen = new Object[4];
        var caller = Thread.currentThread();
        tasks.main(() -> {
            seen[0] = Thread.currentThread().getName();
            seen[1] = Thread.currentThread().isDaemon();
            seen[2] = Thread.currentThread().isVirtual();
            seen[3] = tasks.onMain();
            done.countDown();
        });
        await(done);
        assertEquals(VelocityTasks.ENGINE_THREAD, seen[0]);
        assertEquals(true, seen[1]);
        assertEquals(false, seen[2]);
        assertEquals(true, seen[3]);
        assertFalse(tasks.onMain());
        assertNotEquals(caller.getName(), seen[0]);
    }

    @Test
    void aMainTaskQueuedFromTheEngineThreadRunsAfterTheCurrentOne() throws Exception {
        var order = Collections.synchronizedList(new ArrayList<String>());
        var done = new CountDownLatch(1);
        tasks.main(() -> {
            tasks.main(() -> {
                order.add("inner");
                done.countDown();
            });
            order.add("outer");
        });
        await(done);
        assertEquals(List.of("outer", "inner"), order);
    }

    @Test
    void mainTasksRunOneAtATimeInOrder() throws Exception {
        var order = Collections.synchronizedList(new ArrayList<Integer>());
        var done = new CountDownLatch(1);
        for (var i = 0; i < 50; i++) {
            var n = i;
            tasks.main(() -> order.add(n));
        }
        tasks.main(done::countDown);
        await(done);
        assertEquals(java.util.stream.IntStream.range(0, 50).boxed().toList(), order);
    }

    @Test
    void asyncRunsOnAVirtualThreadThatIsNotMain() throws Exception {
        var done = new CountDownLatch(1);
        var seen = new Object[2];
        tasks.async(() -> {
            seen[0] = Thread.currentThread().isVirtual();
            seen[1] = tasks.onMain();
            done.countDown();
        });
        await(done);
        assertEquals(true, seen[0]);
        assertEquals(false, seen[1]);
    }

    @Test
    void asyncLaterWaitsAndThenRunsAsync() throws Exception {
        var done = new CountDownLatch(1);
        var start = System.nanoTime();
        var virtual = new AtomicBoolean();
        tasks.asyncLater(Duration.ofMillis(150), () -> {
            virtual.set(Thread.currentThread().isVirtual());
            done.countDown();
        });
        await(done);
        assertTrue(System.nanoTime() - start >= 140_000_000L);
        assertTrue(virtual.get());
        var negative = new CountDownLatch(1);
        tasks.asyncLater(Duration.ofSeconds(-1), negative::countDown);
        await(negative);
    }

    @Test
    void aFailingTaskIsReportedAndTheEngineThreadGoesOn() throws Exception {
        var done = new CountDownLatch(1);
        tasks.main(() -> {
            throw new IllegalStateException("boom");
        });
        tasks.main(done::countDown);
        await(done);
        assertEquals(1, failures.size());
        assertEquals("boom", failures.getFirst().getMessage());
    }

    @Test
    void closeLetsQueuedTasksFinishAndRefusesNewOnes() throws Exception {
        var started = new CountDownLatch(1);
        var finished = new AtomicBoolean();
        tasks.main(() -> {
            started.countDown();
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            finished.set(true);
        });
        await(started);
        assertTrue(tasks.close(Duration.ofSeconds(5)));
        assertTrue(finished.get());
        assertTrue(tasks.closed());
        assertThrows(IllegalStateException.class, () -> tasks.main(() -> { }));
        assertThrows(IllegalStateException.class, () -> tasks.async(() -> { }));
        assertThrows(IllegalStateException.class, () -> tasks.asyncLater(Duration.ZERO, () -> { }));
    }

    @Test
    void asMainRunsOnTheEngineThreadAndWaits() throws Exception {
        var on = new boolean[1];
        assertTrue(tasks.asMain(() -> on[0] = tasks.onMain(), Duration.ofSeconds(5)));
        assertTrue(on[0]);
        var nested = new boolean[1];
        assertTrue(tasks.asMain(() -> {
            try {
                nested[0] = tasks.asMain(() -> {
                }, Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, Duration.ofSeconds(5)));
        assertTrue(nested[0]);
    }

    @Test
    void asMainGivesUpOnABusyEngineThreadAndItsJobNeverRuns() throws Exception {
        var go = new CountDownLatch(1);
        var ran = new java.util.concurrent.atomic.AtomicBoolean();
        tasks.main(() -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertFalse(tasks.asMain(() -> ran.set(true), Duration.ofMillis(50)));
        go.countDown();
        assertTrue(tasks.asMain(() -> {
        }, Duration.ofSeconds(5)));
        assertFalse(ran.get());
    }

    @Test
    void closeGivesUpAfterTheWaitAndCloseOnTheEngineThreadDoesNotDeadlock() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        tasks.main(() -> {
            started.countDown();
            try {
                go.await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
        });
        await(started);
        tasks.main(() -> failures.add(new AssertionError("a task that was still waiting ran after the close")));
        assertFalse(tasks.close(Duration.ofMillis(100)));
        assertEquals(1, interrupted.getCount(), "the running task is not interrupted");
        go.countDown();

        var other = new VelocityTasks(failures::add);
        var result = new Object[1];
        var done = new CountDownLatch(1);
        other.main(() -> {
            try {
                result[0] = other.close(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                result[0] = e;
            }
            done.countDown();
        });
        await(done);
        assertEquals(true, result[0]);
    }
}
