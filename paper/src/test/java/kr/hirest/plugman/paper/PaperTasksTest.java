package kr.hirest.plugman.paper;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperTasksTest {
    /** A server whose "global tick" runs only when the test says so, and which remembers every pause call. */
    private static final class FakeHost implements PaperTasks.Host {
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final ScheduledTask task = (ScheduledTask) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ScheduledTask.class}, (p, m, a) -> null);
        RuntimeException rejects;
        List<Runnable> later;

        @Override
        public ScheduledTask globalTick(Runnable r) {
            if (rejects != null) throw rejects;
            synchronized (queue) {
                queue.add(r);
            }
            return task;
        }

        @Override
        public void async(Runnable r) {
            calls.add("async");
            r.run();
        }

        @Override
        public void asyncLater(Duration delay, Runnable r) {
            calls.add("later " + delay.toMillis());
            r.run();
        }

        @Override
        public void onServerThread(Runnable r) {
            if (later == null) r.run();
            else later.add(r);
        }

        @Override
        public void allowPausing(boolean allowed) {
            calls.add("allowPausing " + allowed);
        }

        boolean tick() {
            Runnable next;
            synchronized (queue) {
                next = queue.poll();
            }
            if (next == null) return false;
            next.run();
            return true;
        }
    }

    @Test
    void mainNeverRunsInlineAndHoldsPausingUntilTheLastTaskEnds() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var ran = new ArrayList<String>();

        tasks.main(() -> ran.add("a"));
        tasks.main(() -> ran.add("b"));
        assertEquals(List.of(), ran, "main must wait for the tick");
        assertEquals(List.of("allowPausing false"), host.calls, "taken once, by the first queued task");

        host.tick();
        assertEquals(List.of("a"), ran);
        assertEquals(List.of("allowPausing false"), host.calls, "one task is still queued");
        host.tick();
        assertEquals(List.of("a", "b"), ran);
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
    }

    @Test
    void aTaskThatQueuesAnotherKeepsTheHold() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var ran = new ArrayList<String>();
        tasks.main(() -> {
            ran.add("first");
            tasks.main(() -> ran.add("second"));
        });
        host.tick();
        assertEquals(List.of("first"), ran);
        assertEquals(List.of("allowPausing false"), host.calls, "the second task was queued before the first ended");
        host.tick();
        assertEquals(List.of("first", "second"), ran);
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
    }

    @Test
    void aThrowingTaskStillReleasesAndClearsTheFlag() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        tasks.main(() -> {
            throw new IllegalStateException("boom");
        });
        assertThrows(IllegalStateException.class, host::tick);
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
        assertFalse(tasks.onMain());
    }

    @Test
    void aRejectedTaskGivesTheHoldBack() {
        var host = new FakeHost();
        host.rejects = new IllegalStateException("plugin is disabled");
        var tasks = new PaperTasks(host);
        assertThrows(IllegalStateException.class, () -> tasks.main(() -> { }));
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
        host.rejects = null;
        tasks.main(() -> { });
        host.tick();
        assertEquals(List.of("allowPausing false", "allowPausing true", "allowPausing false", "allowPausing true"), host.calls);
    }

    @Test
    void onMainIsTrueOnlyInsideAMainTaskAndOnlyOnItsThread() throws Exception {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var inside = new AtomicBoolean();
        var elsewhere = new AtomicBoolean(true);
        assertFalse(tasks.onMain());
        tasks.main(() -> {
            inside.set(tasks.onMain());
            var other = new Thread(() -> elsewhere.set(tasks.onMain()));
            other.start();
            try {
                other.join();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });
        assertFalse(tasks.onMain(), "queued work has not run");
        host.tick();
        assertTrue(inside.get());
        assertFalse(elsewhere.get());
        assertFalse(tasks.onMain(), "the flag ends with the task");
    }

    @Test
    void closeReleasesTasksTheSchedulerDroppedAndRefusesNewOnes() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        tasks.main(() -> { });
        tasks.close();
        tasks.close();
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
        assertThrows(IllegalStateException.class, () -> tasks.main(() -> { }));
        host.tick();
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls, "a task that still runs must not release twice");
    }

    @Test
    void asyncWorkGoesToTheAsyncSchedulerAndNeverHoldsPausing() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var ran = new AtomicInteger();
        tasks.async(ran::incrementAndGet);
        tasks.asyncLater(Duration.ofSeconds(2), ran::incrementAndGet);
        tasks.asyncLater(Duration.ofSeconds(-1), ran::incrementAndGet);
        assertEquals(3, ran.get());
        assertEquals(List.of("async", "later 2000", "later 0"), host.calls);
    }

    @Test
    void manyThreadsQueueingAtOnceKeepTheHoldPairedAndBalanced() throws Exception {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var threads = 8;
        var each = 200;
        var start = new CountDownLatch(1);
        var workers = new ArrayList<Thread>();
        var ran = new AtomicInteger();
        for (var i = 0; i < threads; i++) {
            var worker = new Thread(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                for (var j = 0; j < each; j++) tasks.main(ran::incrementAndGet);
                while (host.tick()) {
                    Thread.onSpinWait();
                }
            });
            workers.add(worker);
            worker.start();
        }
        start.countDown();
        for (var worker : workers) worker.join();
        while (host.tick()) {
            Thread.onSpinWait();
        }
        assertEquals(threads * each, ran.get());
        var calls = List.copyOf(host.calls);
        for (var i = 0; i < calls.size(); i++) {
            assertEquals(i % 2 == 0 ? "allowPausing false" : "allowPausing true", calls.get(i), "call " + i);
        }
        assertEquals("allowPausing true", calls.getLast());
    }

    @Test
    void whatIsCapturedAtQueueTimeBelongsToThatTaskOnly() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var number = new AtomicInteger();
        tasks.captureWith(task -> {
            assertTrue(host.task == task);
            return "list " + number.incrementAndGet();
        });
        var seen = new ArrayList<Object>();
        tasks.main(() -> {
            tasks.main(() -> seen.add(tasks.captured().orElseThrow()));
            seen.add(tasks.captured().orElseThrow());
        });
        tasks.main(() -> seen.add(tasks.captured().orElseThrow()));
        assertTrue(tasks.captured().isEmpty());
        while (host.tick()) {
            Thread.onSpinWait();
        }
        assertEquals(List.of("list 1", "list 2", "list 3"), seen, "a task queued later never changes what an earlier one sees");
        assertTrue(tasks.captured().isEmpty());
    }

    @Test
    void aTaskWhoseCaptureCameTooLateIsQueuedOnceMoreAndKeepsTheHold() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var ran = new AtomicInteger();
        tasks.captureWith(task -> null);
        tasks.main(ran::incrementAndGet);
        host.tick();
        assertEquals(0, ran.get(), "not yet");
        assertEquals(List.of("allowPausing false"), host.calls);
        host.tick();
        assertEquals(1, ran.get(), "once more is enough");
        assertFalse(host.tick());
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);

        tasks.main(ran::incrementAndGet);
        host.rejects = new IllegalStateException("disabled meanwhile");
        assertThrows(IllegalStateException.class, host::tick);
        assertEquals("allowPausing true", host.calls.getLast(), "the hold is given back");
    }

    @Test
    void theDisableSectionCountsAsMainAndEndsWithIt() {
        var host = new FakeHost();
        var tasks = new PaperTasks(host);
        var inside = new ArrayList<Boolean>();
        tasks.asMain(() -> {
            inside.add(tasks.onMain());
            assertTrue(tasks.captured().isEmpty());
            tasks.asMain(() -> inside.add(tasks.onMain()));
            inside.add(tasks.onMain());
        });
        assertEquals(List.of(true, true, true), inside);
        assertFalse(tasks.onMain());
        assertThrows(IllegalStateException.class, () -> tasks.asMain(() -> {
            throw new IllegalStateException("boom");
        }));
        assertFalse(tasks.onMain());
        assertEquals(List.of(), host.calls, "no task, no hold");
        tasks.main(() -> {
            tasks.asMain(() -> inside.add(true));
            inside.add(tasks.onMain());
        });
        host.tick();
        assertEquals(List.of(true, true, true, true, true), inside, "inside of a task it changes nothing");
    }

    @Test
    void theHoldIsTakenOnTheServerThreadAndAnOldWishIsNotCarriedOut() {
        var host = new FakeHost();
        host.later = new ArrayList<>();
        var tasks = new PaperTasks(host);
        tasks.main(() -> { });
        assertEquals(List.of(), host.calls, "not from another thread");
        host.later.removeFirst().run();
        assertEquals(List.of("allowPausing false"), host.calls);
        host.tick();
        tasks.main(() -> { });
        while (!host.later.isEmpty()) host.later.removeFirst().run();
        assertEquals(List.of("allowPausing false"), host.calls, "still held: a task is queued again");
        host.tick();
        while (!host.later.isEmpty()) host.later.removeFirst().run();
        assertEquals(List.of("allowPausing false", "allowPausing true"), host.calls);
    }
}
