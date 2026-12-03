package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * The one line that every job touching a report file waits in: jobs run one after another, in the order they were
 * queued, on {@link Tasks#async}. Any thread may queue; a job runs on the async thread, or on the thread of
 * {@link #runNow}.
 *
 * <p>A job never gets lost silently. Each comes with an {@code abandon} step that runs when it cannot run (the
 * scheduler refused the drain, or the job threw); it completes whatever the caller waits for. Problems go to
 * {@code failed}, never to the caller.
 */
final class ReportLane {
    private record Job(Runnable run, Runnable abandon) {
    }

    private final Tasks tasks;
    private final Consumer<Throwable> failed;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private boolean scheduled;
    private final ReentrantLock running = new ReentrantLock();

    ReportLane(Tasks tasks, Consumer<Throwable> failed) {
        this.tasks = tasks;
        this.failed = failed;
    }

    /**
     * Queues a job and makes sure a drain is scheduled. When the scheduler throws (it does once the plugin is
     * disabled), every queued job is abandoned and the next call tries the scheduler again.
     */
    void enqueue(Runnable run, Runnable abandon) {
        synchronized (queue) {
            queue.add(new Job(run, abandon));
            if (scheduled) return;
            scheduled = true;
        }
        try {
            tasks.async(this::drain);
        } catch (Throwable problem) {
            var dropped = new ArrayList<Job>();
            synchronized (queue) {
                scheduled = false;
                dropped.addAll(queue);
                queue.clear();
            }
            report(problem);
            dropped.forEach(this::abandon);
        }
    }

    /**
     * Queues a job and drains the line on this thread, for the shutdown, when no task runs any more.
     */
    void runNow(Runnable run, Runnable abandon) {
        synchronized (queue) {
            queue.add(new Job(run, abandon));
        }
        drain();
    }

    /**
     * Drains the line on this thread.
     *
     * @return false when another thread kept it longer than the limit
     */
    boolean flush(Duration limit) {
        try {
            if (!running.tryLock(limit.toNanos(), TimeUnit.NANOSECONDS)) return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            drain();
        } finally {
            running.unlock();
        }
        return true;
    }

    private void drain() {
        running.lock();
        try {
            while (true) {
                Job job;
                synchronized (queue) {
                    job = queue.poll();
                    if (job == null) {
                        scheduled = false;
                        return;
                    }
                }
                try {
                    job.run().run();
                } catch (Throwable problem) {
                    report(problem);
                    abandon(job);
                }
            }
        } finally {
            running.unlock();
        }
    }

    private void report(Throwable problem) {
        try {
            failed.accept(problem);
        } catch (Throwable ignored) {
            // the log itself failed; there is nobody left to tell
        }
    }

    private void abandon(Job job) {
        try {
            job.abandon().run();
        } catch (Throwable problem) {
            report(problem);
        }
    }
}
