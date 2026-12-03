package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

/**
 * The queue of deep walks: they are heavy, so they run one at a time, each on an async task, and a watch has at most one
 * that is not finished. Any thread may call; a walk that fails, or gives no answer in time, is recorded in its watch and
 * never stops the queue. Every future is completed, at the latest by {@link #close()}. A walk that is given up, and the one
 * that runs when the queue is closed, is cancelled, so that it stops at its next chunk and lets go of the loaders it holds.
 */
final class DeepProbes {
    static final Duration LIMIT = Duration.ofSeconds(10);
    /**
     * A walk that has not answered by then is given up: its limit and a margin.
     */
    static final Duration GIVE_UP = LIMIT.plusSeconds(5);

    private final Tasks tasks;
    private final LeakProbe probe;
    private final InstantSource clock;
    private final Object lock;
    private final Map<Watch, CompletableFuture<Void>> open = new LinkedHashMap<>();
    private Watch running;
    private CompletableFuture<List<Holder>> walking;
    private boolean closed;

    /**
     * @param lock guards the watches
     */
    DeepProbes(Tasks tasks, LeakProbe probe, InstantSource clock, Object lock) {
        this.tasks = tasks;
        this.probe = probe;
        this.clock = clock;
        this.lock = lock;
    }

    /**
     * The walk of the watch that waits or runs.
     */
    Optional<CompletableFuture<Void>> pending(Watch watch) {
        synchronized (lock) {
            return Optional.ofNullable(open.get(watch));
        }
    }

    /**
     * Queues a walk, or joins the one that waits or runs.
     */
    CompletableFuture<Void> request(Watch watch) {
        CompletableFuture<Void> done;
        synchronized (lock) {
            if (closed) return CompletableFuture.completedFuture(null);
            done = open.computeIfAbsent(watch, key -> new CompletableFuture<>());
        }
        pump();
        return done;
    }

    void close() {
        List<CompletableFuture<Void>> left;
        CompletableFuture<List<Holder>> stale;
        synchronized (lock) {
            closed = true;
            left = List.copyOf(open.values());
            open.clear();
            running = null;
            stale = walking;
            walking = null;
        }
        if (stale != null) stale.cancel(true);
        left.forEach(done -> done.complete(null));
    }

    private void pump() {
        while (true) {
            var skipped = new ArrayList<CompletableFuture<Void>>();
            Watch next = null;
            synchronized (lock) {
                if (closed || running != null) return;
                for (var entries = open.entrySet().iterator(); entries.hasNext() && next == null; ) {
                    var entry = entries.next();
                    if (!entry.getKey().collected() && !entry.getKey().dropped()) {
                        next = entry.getKey();
                        continue;
                    }
                    skipped.add(entry.getValue());
                    entries.remove();
                }
                running = next;
            }
            skipped.forEach(done -> done.complete(null));
            if (next == null || start(next)) return;
        }
    }

    /**
     * @return false when the server takes no task any more, and the walk was given up for that
     */
    private boolean start(Watch watch) {
        CompletableFuture<Void> done;
        synchronized (lock) {
            done = open.get(watch);
        }
        if (done == null) return true;
        try {
            tasks.asyncLater(GIVE_UP, () -> finish(watch, done, null, new TimeoutException("no answer")));
            tasks.async(() -> walk(watch, done));
            return true;
        } catch (Throwable t) {
            settle(watch, done, null, t);
            return false;
        }
    }

    private void walk(Watch watch, CompletableFuture<Void> done) {
        synchronized (lock) {
            if (open.get(watch) != done) return;
        }
        CompletableFuture<List<Holder>> started;
        try {
            started = Objects.requireNonNull(probe.deep(watch.ticket, LIMIT), "walk");
        } catch (Throwable t) {
            finish(watch, done, null, t);
            return;
        }
        boolean current;
        synchronized (lock) {
            current = open.get(watch) == done;
            if (current) walking = started;
        }
        if (!current) {
            started.cancel(true);
            return;
        }
        started.whenComplete((holders, failure) -> finish(watch, done, holders, failure));
    }

    private void finish(Watch watch, CompletableFuture<Void> done, List<Holder> holders, Throwable failure) {
        settle(watch, done, holders, failure);
        pump();
    }

    /**
     * The first answer of a walk counts; a later one, also after the walk was given up, changes nothing.
     */
    private void settle(Watch watch, CompletableFuture<Void> done, List<Holder> holders, Throwable failure) {
        CompletableFuture<List<Holder>> stale;
        synchronized (lock) {
            if (open.get(watch) != done) return;
            open.remove(watch);
            running = null;
            stale = walking;
            walking = null;
            watch.walked(clock.instant());
            try {
                if (failure == null) watch.deepFound(holders);
                else watch.probeFailed(failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure);
            } catch (Throwable t) {
                watch.probeFailed(t);
            }
        }
        if (stale != null) stale.cancel(true);
        done.complete(null);
    }
}
