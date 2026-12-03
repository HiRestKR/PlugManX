package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.leak.LeakEntry;
import kr.hirest.plugman.core.leak.LeakTracker;
import kr.hirest.plugman.core.leak.Verdict;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.report.LeakNotes;
import kr.hirest.plugman.core.report.Reports;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Follows the leak tracking of every reported operation. A plugin that turns into a suspect gets one console line. The
 * report gets its leak state once: when all class loaders were collected, when each of the others is a suspect that the
 * deep probe has looked at, or after the last check of the tracker. Keeps names and times only. Any thread.
 */
final class LeakReports {
    private static final Logger LOG = LoggerFactory.getLogger(LeakReports.class);
    /**
     * Each a little after a check of the tracker; the deep probe of a suspect starts at five minutes.
     */
    private static final List<Duration> CHECKS = List.of(Duration.ofSeconds(15), Duration.ofMinutes(1), Duration.ofMinutes(6),
        Duration.ofMinutes(12), Duration.ofMinutes(31), Duration.ofMinutes(61), Duration.ofMinutes(181), Duration.ofMinutes(361));
    private static final int DEEP_PROBED = 2;
    private static final int SETTLED_KEPT = 64;

    /**
     * One tracked unload.
     *
     * @param nth tells unloads of the same plugin in the same instant apart, the first is 0
     */
    record Key(PluginId plugin, Instant unloadedAt, int nth) {
    }

    private static final class Watch {
        final Set<Key> keys = new HashSet<>();
        final Set<Key> told = new HashSet<>();
    }

    private final LeakTracker tracker;
    private final Reports reports;
    private final Tasks tasks;
    private final Consumer<Reason> console;
    private final Map<String, Watch> watched = new HashMap<>();
    /**
     * The keys of reports that have their notes. A bundle of the same operation may come late; its notes must not
     * replace the others.
     */
    private final Map<String, Set<Key>> settled = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<Key>> eldest) {
            return size() > SETTLED_KEPT;
        }
    };
    private final Object tracking = new Object();

    LeakReports(LeakTracker tracker, Reports reports, Tasks tasks, Consumer<Reason> console) {
        this.tracker = tracker;
        this.reports = reports;
        this.tasks = tasks;
        this.console = console;
    }

    /**
     * Hands the ticket to the tracker. Empty when there is nothing to watch. One at a time, so that the newest entry of
     * the plugin is the one of this ticket.
     */
    Optional<Key> track(UnloadTicket ticket) {
        synchronized (tracking) {
            tracker.track(ticket);
            if (ticket.loaders().isEmpty()) return Optional.empty();
            return keyed().keySet().stream().filter(key -> key.plugin().equals(ticket.id())).findFirst();
        }
    }

    void watch(String reportId, Collection<Key> keys) {
        if (keys.isEmpty()) return;
        synchronized (watched) {
            var known = watched.get(reportId);
            if (known != null) {
                known.keys.addAll(keys);
                return;
            }
            var made = new Watch();
            made.keys.addAll(keys);
            made.keys.addAll(settled.getOrDefault(reportId, Set.of()));
            watched.put(reportId, made);
        }
        schedule(reportId, 0);
    }

    private void schedule(String reportId, int index) {
        try {
            var delay = index == 0 ? CHECKS.getFirst() : CHECKS.get(index).minus(CHECKS.get(index - 1));
            tasks.asyncLater(delay, () -> check(reportId, index));
        } catch (Throwable t) {
            forget(reportId);
            LOG.debug("The leak state of report {} will not be written", reportId, t);
        }
    }

    private void check(String reportId, int index) {
        var entries = keyed();
        Watch watch;
        var news = new HashMap<Key, LeakEntry>();
        synchronized (watched) {
            watch = watched.get(reportId);
            if (watch == null) return;
            entries.keySet().retainAll(watch.keys);
            entries.forEach((key, entry) -> {
                if (entry.verdict() == Verdict.SUSPECT && watched.get(reportId).told.add(key)) news.put(key, entry);
            });
        }
        news.forEach((key, entry) -> console.accept(Reason.of(MessageKey.LEAK_SUSPECT, entry.plugin().name(), entry.version(), reportId)));
        if (entries.isEmpty()) {
            forget(reportId);
        } else if (index == CHECKS.size() - 1 || settled(entries.values(), index)) {
            forget(reportId);
            reports.attachLeaks(reportId, LeakNotes.of(List.copyOf(entries.values())));
        } else {
            schedule(reportId, index + 1);
        }
    }

    private static boolean settled(Collection<LeakEntry> entries, int index) {
        return entries.stream().allMatch(entry -> entry.verdict() == Verdict.COLLECTED
            || index >= DEEP_PROBED && entry.verdict() == Verdict.SUSPECT && entry.probed());
    }

    private void forget(String reportId) {
        synchronized (watched) {
            var watch = watched.remove(reportId);
            if (watch != null) settled.put(reportId, watch.keys);
        }
    }

    /**
     * Every entry of the tracker with its key, the newest first.
     */
    private Map<Key, LeakEntry> keyed() {
        var counts = new HashMap<Key, Integer>();
        var oldestFirst = new LinkedHashMap<Key, LeakEntry>();
        for (var entry : tracker.entries().reversed()) {
            var nth = counts.merge(new Key(entry.plugin(), entry.unloadedAt(), 0), 1, Integer::sum) - 1;
            oldestFirst.put(new Key(entry.plugin(), entry.unloadedAt(), nth), entry);
        }
        return new LinkedHashMap<>(oldestFirst.reversed());
    }
}
