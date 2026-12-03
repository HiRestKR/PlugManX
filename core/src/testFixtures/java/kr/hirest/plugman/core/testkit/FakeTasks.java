package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.concurrent.Callable;

/**
 * Tasks that run only when the test says so, on the thread of the test. Main tasks queued during a tick run in the next
 * one. {@link #onMain()} is true only while a tick runs main tasks, so code called straight from a test is off main.
 *
 * <p>What a task throws comes out of the method that ran it, after the other tasks of that round have run.
 *
 * <p>Modes for what a real server does to a plugin that is being disabled: {@link #cancelQueued} drops what waits,
 * {@link #rejecting} refuses every new task. {@link #asyncOn} hands async tasks to a real second thread, for race tests.
 */
public final class FakeTasks implements Tasks {
    public static final Duration TICK = Duration.ofMillis(50);
    private static final int IDLE_LIMIT = 1_000;

    private record Delayed(long due, long order, Runnable task) {
    }

    private final VirtualClock clock;
    private final Violations violations;
    private final Queue<Runnable> main = new ArrayDeque<>();
    private final Queue<Runnable> async = new ArrayDeque<>();
    private final PriorityQueue<Delayed> delayed =
        new PriorityQueue<>(Comparator.comparingLong(Delayed::due).thenComparingLong(Delayed::order));
    private long order;
    private long tick;
    private volatile Thread mainThread;
    private volatile Thread runner;
    private volatile boolean rejecting;
    private volatile java.util.concurrent.Executor asyncExecutor;

    FakeTasks(VirtualClock clock, Violations violations) {
        this.clock = clock;
        this.violations = violations;
    }

    @Override
    public void main(Runnable r) {
        refuseWhenDisabled();
        synchronized (main) {
            main.add(Objects.requireNonNull(r));
        }
    }

    @Override
    public void async(Runnable r) {
        refuseWhenDisabled();
        var executor = asyncExecutor;
        if (executor != null) {
            executor.execute(Objects.requireNonNull(r));
            return;
        }
        synchronized (async) {
            async.add(Objects.requireNonNull(r));
        }
    }

    @Override
    public void asyncLater(Duration d, Runnable r) {
        Objects.requireNonNull(r);
        refuseWhenDisabled();
        synchronized (delayed) {
            delayed.add(new Delayed(clock.nanos() + Math.max(0, d.toNanos()), order++, r));
        }
    }

    @Override
    public boolean onMain() {
        return mainThread == Thread.currentThread();
    }

    /**
     * Mode "rejects": every new task is refused with an exception, as a server does for a disabled plugin.
     */
    public FakeTasks rejecting(boolean value) {
        rejecting = value;
        return this;
    }

    /**
     * Mode "cancelled on disable": drops every queued and delayed task without running it.
     *
     * @return how many were dropped
     */
    public int cancelQueued() {
        var dropped = take(main).size() + take(async).size();
        synchronized (delayed) {
            dropped += delayed.size();
            delayed.clear();
        }
        return dropped;
    }

    /**
     * Both modes at once: what a plugin sees while it is being disabled.
     */
    public void disable() {
        cancelQueued();
        rejecting(true);
    }

    /**
     * Async tasks run on this executor at once instead of waiting for {@link #runAsync}; null puts them back in the
     * queue. For race tests that need a real second thread.
     */
    public FakeTasks asyncOn(java.util.concurrent.Executor executor) {
        asyncExecutor = executor;
        return this;
    }

    /**
     * Runs code as the main thread, now: no tick passes and no queued task runs.
     */
    public <T> T asMain(Callable<T> code) throws Exception {
        var before = mainThread;
        mainThread = Thread.currentThread();
        try {
            return code.call();
        } finally {
            mainThread = before;
        }
    }

    /**
     * Number of ticks so far.
     */
    public long tickNumber() {
        return tick;
    }

    public int mainQueued() {
        synchronized (main) {
            return main.size();
        }
    }

    /**
     * One server tick: moves the clock by 50 ms and runs the main tasks that were queued before.
     */
    public void tick() {
        enterRound();
        try {
            clock.advance(TICK);
            tick++;
            mainThread = Thread.currentThread();
            runRound(take(main));
        } finally {
            mainThread = null;
            runner = null;
        }
    }

    /**
     * Runs async tasks, also those that are due or queued meanwhile, until none is left. The clock stands still.
     */
    public void runAsync() {
        enterRound();
        try {
            for (var round = 0; ; round++) {
                if (round > IDLE_LIMIT) throw new IllegalStateException("async tasks keep queueing new ones");
                takeDue();
                var tasks = take(async);
                if (tasks.isEmpty()) return;
                runRound(tasks);
            }
        } finally {
            runner = null;
        }
    }

    /**
     * Runs async tasks and ticks until nothing is queued. Delayed tasks that are not due stay.
     */
    public void runUntilIdle() {
        for (var round = 0; round < IDLE_LIMIT; round++) {
            runAsync();
            if (mainQueued() == 0) return;
            tick();
        }
        throw new IllegalStateException("not idle after " + IDLE_LIMIT + " ticks");
    }

    /**
     * Lets time pass: every delayed task runs at its own time, and everything it starts runs until idle.
     */
    public void advance(Duration duration) {
        var end = clock.nanos() + duration.toNanos();
        runUntilIdle();
        while (true) {
            long due;
            synchronized (delayed) {
                var next = delayed.peek();
                if (next == null || next.due() > end) break;
                due = next.due();
            }
            if (due > clock.nanos()) clock.advance(Duration.ofNanos(due - clock.nanos()));
            runUntilIdle();
        }
        if (end > clock.nanos()) clock.advance(Duration.ofNanos(end - clock.nanos()));
    }

    /**
     * Runs code on the fake main thread, in a tick of its own after everything that is queued already.
     */
    public <T> T callMain(Callable<T> code) throws Exception {
        var outcome = new Object() {
            T value;
            Exception failure;
        };
        main(() -> {
            try {
                outcome.value = code.call();
            } catch (Exception e) {
                outcome.failure = e;
            }
        });
        tick();
        if (outcome.failure != null) throw outcome.failure;
        return outcome.value;
    }

    void requireMain(String call) {
        if (!onMain()) throw violations.fail(call + " was called off the main thread");
    }

    void requireOffMain(String call) {
        if (onMain()) throw violations.fail(call + " was called on the main thread");
    }

    private void refuseWhenDisabled() {
        if (rejecting) throw new IllegalStateException("the plugin is disabled: no task is accepted");
    }

    private void enterRound() {
        if (runner != null) throw new IllegalStateException("tasks are already running");
        runner = Thread.currentThread();
    }

    private void takeDue() {
        synchronized (delayed) {
            while (!delayed.isEmpty() && delayed.peek().due() <= clock.nanos()) async(delayed.poll().task());
        }
    }

    private static ArrayList<Runnable> take(Queue<Runnable> queue) {
        synchronized (queue) {
            var tasks = new ArrayList<>(queue);
            queue.clear();
            return tasks;
        }
    }

    private static void runRound(ArrayList<Runnable> tasks) {
        Throwable first = null;
        for (var task : tasks) {
            try {
                task.run();
            } catch (Throwable t) {
                if (first == null) first = t;
                else first.addSuppressed(t);
            }
        }
        if (first instanceof Error error) throw error;
        if (first instanceof RuntimeException exception) throw exception;
    }
}
