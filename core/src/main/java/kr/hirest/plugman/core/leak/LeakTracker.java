package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Watches whether the class loaders of unloaded plugins are collected, and reports who holds them if not. Across calls
 * it keeps weak references, strings and numbers only, never a loader, and it never asks for a collection. The verdict
 * follows from the weak references and from two canaries that were released after the unload, not from time. Probes run
 * at the scheduled times and on demand, at most once per 30 s per entry. All methods may be called from any
 * thread; a failing probe is recorded in the entry. {@link #close()} stops everything and forgets all entries.
 */
public final class LeakTracker implements AutoCloseable {
    public static final int MAX_ENTRIES = 100;
    static final Duration PROBE_GAP = Duration.ofSeconds(30);

    private final Tasks tasks;
    private final LeakProbe probe;
    private final CanarySource canaries;
    private final InstantSource clock;
    private final Object lock = new Object();
    private final ArrayDeque<Watch> watches = new ArrayDeque<>();
    private final Set<CompletableFuture<Void>> openCheap = new HashSet<>();
    private final DeepProbes deep;
    private boolean closed;

    public LeakTracker(Tasks tasks, LeakProbe probe, CanarySource canaries, InstantSource clock) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.canaries = Objects.requireNonNull(canaries, "canaries");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.deep = new DeepProbes(tasks, probe, clock, lock);
    }

    /**
     * Starts watching one unload. Call it after the unload; a ticket without loaders is not watched.
     */
    public void track(UnloadTicket ticket) {
        add(List.of(ticket), null);
    }

    /**
     * Like {@link #track(UnloadTicket)}, with the version shown for the entry.
     */
    public void track(UnloadTicket ticket, String version) {
        add(List.of(ticket), Objects.requireNonNull(version, "version"));
    }

    /**
     * Starts watching every ticket of one operation. They share two canaries, so call it after all of them were unloaded.
     */
    public void trackAll(Collection<UnloadTicket> tickets) {
        add(List.copyOf(tickets), null);
    }

    /**
     * The tracked unloads, newest first, judged now.
     */
    public List<LeakEntry> entries() {
        synchronized (lock) {
            var now = clock.instant();
            var list = new ArrayList<LeakEntry>();
            var newestFirst = watches.descendingIterator();
            while (newestFirst.hasNext()) {
                var watch = newestFirst.next();
                watch.evaluate(now);
                list.add(watch.snapshot(now));
            }
            return List.copyOf(list);
        }
    }

    /**
     * Runs both probes for every entry that is not collected, except those whose deep walk started or ended in the last
     * 30 s (the cheap probe of the schedule does not count); a deep walk that still waits or runs is joined. The future completes with {@link #entries()} when they are done, or at {@link #close()}.
     */
    public CompletableFuture<List<LeakEntry>> probeNow() {
        List<Watch> open;
        synchronized (lock) {
            if (closed) return CompletableFuture.completedFuture(List.of());
            var now = clock.instant();
            open = watches.stream().filter(w -> w.evaluate(now) != Verdict.COLLECTED).toList();
        }
        var running = open.stream().map(w -> startProbe(w, true)).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(running).thenApply(done -> entries());
    }

    @Override
    public void close() {
        List<CompletableFuture<Void>> left;
        synchronized (lock) {
            closed = true;
            watches.forEach(Watch::drop);
            watches.clear();
            left = List.copyOf(openCheap);
            openCheap.clear();
        }
        left.forEach(done -> done.complete(null));
        deep.close();
    }

    private void add(Collection<UnloadTicket> tickets, String version) {
        var watched = tickets.stream().filter(t -> !t.loaders().isEmpty()).toList();
        if (watched.isEmpty() || isClosed()) return;
        var released = canaries.release(Watch.CANARIES_NEEDED);
        var created = new ArrayList<Watch>();
        synchronized (lock) {
            if (closed) return;
            var now = clock.instant();
            for (var ticket : watched) {
                var watch = new Watch(ticket, version != null ? version : ticket.version(), now, released);
                watches.add(watch);
                created.add(watch);
            }
            evict(now);
        }
        created.forEach(watch -> scheduleCheck(watch, 0));
    }

    private void evict(Instant now) {
        while (watches.size() > MAX_ENTRIES) {
            var victim = watches.stream().filter(w -> w.evaluate(now) == Verdict.COLLECTED).findFirst()
                .orElse(watches.getFirst());
            watches.remove(victim);
            victim.drop();
        }
    }

    private void scheduleCheck(Watch watch, int index) {
        try {
            tasks.asyncLater(LeakSchedule.delayBefore(index), () -> check(watch, index));
        } catch (Throwable t) {
            synchronized (lock) {
                watch.probeFailed(t);
                watch.stopWatching();
            }
        }
    }

    private void check(Watch watch, int index) {
        synchronized (lock) {
            if (closed || watch.dropped()) return;
            if (watch.evaluate(clock.instant()) == Verdict.COLLECTED) return;
            if (index + 1 == LeakSchedule.checks()) watch.stopWatching();
        }
        if (index + 1 < LeakSchedule.checks()) scheduleCheck(watch, index + 1);
        if (index == LeakSchedule.CHEAP_AT) startProbe(watch, false);
        if (index == LeakSchedule.DEEP_AT) startProbe(watch, true);
    }

    private CompletableFuture<Void> startProbe(Watch watch, boolean withDeep) {
        var cheapDone = new CompletableFuture<Void>();
        synchronized (lock) {
            var nothing = CompletableFuture.<Void>completedFuture(null);
            if (closed) return nothing;
            if (!watch.claimProbe(clock.instant(), PROBE_GAP, withDeep)) return withDeep ? deep.pending(watch).orElse(nothing) : nothing;
            openCheap.add(cheapDone);
        }
        try {
            tasks.main(() -> runCheap(watch, cheapDone));
        } catch (Throwable t) {
            cheapOver(watch, cheapDone, t);
        }
        return withDeep ? CompletableFuture.allOf(cheapDone, deep.request(watch)) : cheapDone;
    }

    private void runCheap(Watch watch, CompletableFuture<Void> done) {
        Throwable failure = null;
        try {
            if (isClosed()) return;
            var holders = probe.cheap(watch.ticket);
            synchronized (lock) {
                watch.cheapFound(holders);
            }
        } catch (Throwable t) {
            failure = t;
        } finally {
            cheapOver(watch, done, failure);
        }
    }

    private void cheapOver(Watch watch, CompletableFuture<Void> done, Throwable failure) {
        synchronized (lock) {
            openCheap.remove(done);
            if (failure != null) watch.probeFailed(failure);
        }
        done.complete(null);
    }

    private boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }
}
