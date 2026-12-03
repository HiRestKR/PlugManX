package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * {@link Tasks} on one daemon platform thread, {@value #ENGINE_THREAD}, and on virtual threads. The engine thread is
 * never a netty thread and may block (plugin code runs on the executor of its own plugin with a timeout, so a stuck plugin
 * cannot hold it forever). Any thread may call every method.
 *
 * <p>{@link #main} always queues, also when it is called on the engine thread itself, so a task never runs inside the call
 * that queued it. {@link #onMain()} is true exactly on the engine thread. A task that throws is reported to the failure
 * handler and the thread goes on. {@link #close} refuses new work and lets the queued work finish.
 */
public final class VelocityTasks implements Tasks {
    public static final String ENGINE_THREAD = "PlugManX-Engine";
    private static final String TIMER_THREAD = "PlugManX-Timer";

    private final Consumer<Throwable> failures;
    private final ThreadPoolExecutor engine;
    private final ExecutorService async = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("PlugManX-Async-", 0).factory());
    private final ScheduledThreadPoolExecutor timer;
    private volatile Thread engineThread;
    private volatile boolean closed;

    /**
     * @param failures receives every exception that ends a task; it runs on the thread of the task
     */
    public VelocityTasks(Consumer<Throwable> failures) {
        this.failures = Objects.requireNonNull(failures, "failures");
        engine = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), runnable -> {
            var thread = Thread.ofPlatform().name(ENGINE_THREAD).daemon().unstarted(runnable);
            engineThread = thread;
            return thread;
        });
        timer = new ScheduledThreadPoolExecutor(1, runnable -> Thread.ofPlatform().name(TIMER_THREAD).daemon().priority(Thread.MIN_PRIORITY).unstarted(runnable));
        timer.setRemoveOnCancelPolicy(true);
        timer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public void main(Runnable r) {
        Objects.requireNonNull(r, "r");
        try {
            engine.execute(() -> run(r));
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("PlugManX tasks are closed", e);
        }
    }

    @Override
    public void async(Runnable r) {
        Objects.requireNonNull(r, "r");
        try {
            async.execute(() -> run(r));
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("PlugManX tasks are closed", e);
        }
    }

    @Override
    public void asyncLater(Duration d, Runnable r) {
        Objects.requireNonNull(d, "d");
        Objects.requireNonNull(r, "r");
        try {
            timer.schedule(() -> async(r), d.isNegative() ? 0 : d.toNanos(), TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            throw new IllegalStateException("PlugManX tasks are closed", e);
        }
    }

    @Override
    public boolean onMain() {
        return Thread.currentThread() == engineThread;
    }

    /**
     * Refuses new tasks, drops the timers that have not fired, and waits for the queued engine tasks. On the engine thread
     * itself it does not wait.
     *
     * @param wait the longest time to wait for the engine tasks
     * @return whether every queued engine task finished; otherwise the waiting ones are dropped, and the running one, which may
     *     wait for a plugin's constructor, is not interrupted: its thread is a daemon
     */
    public boolean close(Duration wait) throws InterruptedException {
        closed = true;
        timer.shutdownNow();
        engine.shutdown();
        var done = onMain() || engine.awaitTermination(wait.toNanos(), TimeUnit.NANOSECONDS);
        if (!done) engine.getQueue().clear();
        async.shutdown();
        return done;
    }

    /**
     * Runs a job on the engine thread and waits for it: at most {@code start} until it begins, then until it is done. A job
     * that did not begin in time never runs. For the end of PlugManX; not on the engine thread itself, where it runs at once.
     *
     * @return whether the job ran
     */
    public boolean asMain(Runnable job, Duration start) throws InterruptedException {
        Objects.requireNonNull(job, "job");
        if (onMain()) {
            run(job);
            return true;
        }
        var begun = new AtomicBoolean();
        var started = new CountDownLatch(1);
        var ended = new CountDownLatch(1);
        main(() -> {
            if (!begun.compareAndSet(false, true)) return;
            started.countDown();
            try {
                job.run();
            } finally {
                ended.countDown();
            }
        });
        if (!started.await(start.toNanos(), TimeUnit.NANOSECONDS) && begun.compareAndSet(false, true)) return false;
        ended.await();
        return true;
    }

    /** Whether {@link #close} was called. */
    public boolean closed() {
        return closed;
    }

    private void run(Runnable r) {
        try {
            r.run();
        } catch (Throwable thrown) {
            failures.accept(thrown);
        }
    }
}
