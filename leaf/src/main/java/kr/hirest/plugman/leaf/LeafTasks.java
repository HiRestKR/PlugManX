package kr.hirest.plugman.leaf;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * {@link Tasks} on the Leaf global region scheduler and async scheduler. Any thread may call every method.
 *
 * <p>{@link #main} always waits for the next global tick, never runs inline. From the first queued main task until none
 * is left, the server is kept from pausing when empty ({@code Server.allowPausing(plugin, false)}), because a paused
 * server does not tick the global scheduler. The hold is taken and released
 * on the server thread only, because the server keeps it in a plain {@code HashSet} that it walks in every tick: a task
 * queued elsewhere asks the server's own executor, which also works while the server is paused. {@link #close()} releases
 * it for tasks the scheduler dropped.
 *
 * <p>{@link #onMain()} is true only inside a task started by {@link #main}: events, commands and clicks also run on the
 * primary thread, and none of them may do engine work.
 */
public final class LeafTasks implements Tasks {
    /** What the adapter needs from the server; {@link ServerHost} in production, a fake in tests. */
    interface Host {
        /** Runs on the next global tick, never inline. Returns the queued task. */
        ScheduledTask globalTick(Runnable r);

        void async(Runnable r);

        void asyncLater(Duration delay, Runnable r);

        /** Now when this is the server thread, otherwise there as soon as possible, also while the server is paused. */
        void onServerThread(Runnable r);

        /** {@code Server.allowPausing(plugin, allowed)}; on the server thread only. */
        void allowPausing(boolean allowed);
    }

    /** One queued main task and what was captured when it was queued. */
    private static final class Slot {
        private final Runnable work;
        private final boolean last;
        private volatile Object captured;

        private Slot(Runnable work, boolean last) {
            this.work = work;
            this.last = last;
        }
    }

    private final Host host;
    private final Object lock = new Object();
    private final ThreadLocal<Slot> inside = new ThreadLocal<>();
    private volatile Function<ScheduledTask, ?> capture;
    private int pending;
    private boolean held;
    private boolean closed;

    public LeafTasks(org.bukkit.plugin.Plugin plugin) {
        this(new ServerHost(plugin));
    }

    LeafTasks(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    @Override
    public void main(Runnable r) {
        Objects.requireNonNull(r, "r");
        acquire();
        try {
            queue(new Slot(r, false));
        } catch (RuntimeException | Error e) {
            release();
            throw e;
        }
    }

    @Override
    public void async(Runnable r) {
        Objects.requireNonNull(r, "r");
        host.async(r);
    }

    @Override
    public void asyncLater(Duration d, Runnable r) {
        Objects.requireNonNull(d, "d");
        Objects.requireNonNull(r, "r");
        host.asyncLater(d.isNegative() ? Duration.ZERO : d, r);
    }

    @Override
    public boolean onMain() {
        return inside.get() != null;
    }

    /**
     * From now on every main task is handed to {@code capture} right after it is queued; what that returns is
     * {@link #captured()} while the task runs. Null means it came too late, which can happen to a task queued off the
     * main thread at the very end of a tick: the task is then queued once more, from the main thread, before it runs.
     */
    public void captureWith(Function<ScheduledTask, ?> capture) {
        this.capture = Objects.requireNonNull(capture, "capture");
    }

    /** What was captured for the main task that is running on this thread; empty outside of one and in {@link #asMain}. */
    public Optional<Object> captured() {
        var slot = inside.get();
        return slot == null ? Optional.empty() : Optional.ofNullable(slot.captured);
    }

    /**
     * Runs {@code r} now and counts it as a main task. Only for PlugManX's own {@code onDisable}, where the operations
     * that still run are brought to an end at once and no task can be queued any more.
     */
    public void asMain(Runnable r) {
        var outer = inside.get();
        if (outer == null) inside.set(new Slot(r, true));
        try {
            r.run();
        } finally {
            if (outer == null) inside.remove();
        }
    }

    /**
     * Gives up the hold on pausing and refuses new main tasks. Queued tasks that the scheduler already dropped (it
     * cancels a disabled plugin's tasks) would never release it, so this does. Called when PlugManX is disabled.
     */
    public void close() {
        synchronized (lock) {
            closed = true;
            if (pending > 0) {
                pending = 0;
            }
        }
        host.onServerThread(this::sync);
    }

    private void acquire() {
        synchronized (lock) {
            if (closed) throw new IllegalStateException("PlugManX tasks are closed");
            if (pending++ > 0) return;
        }
        host.onServerThread(this::sync);
    }

    private void release() {
        synchronized (lock) {
            if (pending == 0 || --pending > 0) return;
        }
        host.onServerThread(this::sync);
    }

    /** On the server thread: makes the hold what is wanted now, whatever was wanted when this was asked for. */
    private void sync() {
        synchronized (lock) {
            var wanted = pending > 0;
            if (wanted == held) return;
            held = wanted;
            host.allowPausing(!wanted);
        }
    }

    private void queue(Slot slot) {
        var task = host.globalTick(() -> runMain(slot));
        var catcher = capture;
        if (catcher != null && task != null) slot.captured = catcher.apply(task);
    }

    private void runMain(Slot slot) {
        if (capture != null && slot.captured == null && !slot.last) {
            try {
                queue(new Slot(slot.work, true));
            } catch (RuntimeException | Error e) {
                release();
                throw e;
            }
            return;
        }
        inside.set(slot);
        try {
            slot.work.run();
        } finally {
            inside.remove();
            release();
        }
    }
}
