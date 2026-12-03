package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * What the tracker knows about one unload. It holds the ticket, whose loaders are weak, weak references to canaries, and
 * strings: never a loader. All access is under the lock of the tracker.
 */
final class Watch {
    static final int CANARIES_NEEDED = 2;
    static final int MAX_HOLDERS = 50;

    final UnloadTicket ticket;
    final String version;
    final Instant unloadedAt;
    private final List<WeakReference<ClassLoader>> canaries;
    private Verdict verdict = Verdict.WAITING;
    private Duration collectedAfter;
    private List<Holder> cheap = List.of();
    private List<Holder> deep = List.of();
    private boolean probed;
    private String probeFailure;
    private Instant lastCheap;
    private Instant lastDeep;
    private boolean watching = true;
    private boolean dropped;

    Watch(UnloadTicket ticket, String version, Instant unloadedAt, List<WeakReference<ClassLoader>> canaries) {
        this.ticket = ticket;
        this.version = version;
        this.unloadedAt = unloadedAt;
        this.canaries = List.copyOf(canaries);
    }

    /**
     * The canaries are read before the loaders. A collection that frees both between the two reads is then seen as
     * COLLECTED, never as SUSPECT. Nothing here depends on time or on how often the collector ran.
     */
    Verdict evaluate(Instant now) {
        if (verdict == Verdict.COLLECTED) return verdict;
        var cleared = 0;
        for (var canary : canaries) if (canary.refersTo(null)) cleared++;
        var alive = false;
        for (var loader : ticket.loaders()) if (!loader.refersTo(null)) alive = true;
        if (!alive) {
            verdict = Verdict.COLLECTED;
            collectedAfter = Duration.between(unloadedAt, now);
            cheap = List.of();
            deep = List.of();
            watching = false;
        } else if (cleared >= CANARIES_NEEDED) {
            verdict = Verdict.SUSPECT;
        }
        return verdict;
    }

    boolean collected() {
        return verdict == Verdict.COLLECTED;
    }

    boolean dropped() {
        return dropped;
    }

    void drop() {
        dropped = true;
        watching = false;
    }

    void stopWatching() {
        watching = false;
    }

    /**
     * True when a probe may start now. A probe with a deep walk starts unless a deep walk started or ended in the last
     * {@code gap}, whatever cheap probes ran meanwhile: a request must not be answered with the result of the automatic
     * cheap probe alone. A cheap probe on its own starts unless any probe started in that time.
     */
    boolean claimProbe(Instant now, Duration gap, boolean withDeep) {
        if (dropped || verdict == Verdict.COLLECTED) return false;
        var last = withDeep ? lastDeep : lastCheap;
        if (last != null && Duration.between(last, now).compareTo(gap) < 0) return false;
        lastCheap = now;
        if (withDeep) lastDeep = now;
        return true;
    }

    /**
     * A deep walk is over: the gap to the next probe counts from here.
     */
    void walked(Instant now) {
        lastDeep = now;
    }

    void cheapFound(List<Holder> holders) {
        if (verdict == Verdict.COLLECTED) return;
        cheap = bounded(holders);
        probed = true;
    }

    void deepFound(List<Holder> holders) {
        if (verdict == Verdict.COLLECTED) return;
        deep = bounded(holders);
        probed = true;
    }

    /**
     * Keeps the class name of each kind of failure once. The exception itself is not kept: its stack holds frames of
     * the plugin that was unloaded.
     */
    void probeFailed(Throwable failure) {
        var name = failure.getClass().getName();
        if (probeFailure == null) probeFailure = name;
        else if (!probeFailure.contains(name)) probeFailure += ", " + name;
    }

    LeakEntry snapshot(Instant now) {
        var merged = new LinkedHashSet<>(cheap);
        merged.addAll(deep);
        var shown = merged.stream().limit(MAX_HOLDERS).toList();
        var observed = collectedAfter != null ? collectedAfter : Duration.between(unloadedAt, now);
        return new LeakEntry(ticket.id(), version, unloadedAt, verdict, observed, shown, probed,
            Optional.ofNullable(probeFailure), watching);
    }

    private static List<Holder> bounded(List<Holder> holders) {
        return List.copyOf(holders.subList(0, Math.min(MAX_HOLDERS, holders.size())));
    }
}
