package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.op.LeakSink;
import kr.hirest.plugman.core.op.ReportSink;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.report.ReportRef;
import kr.hirest.plugman.core.report.Reports;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Connects an operation with its report. The report of one bundle is written in TRACK, after the result is known; an
 * {@code all} operation that was started through {@link Launcher} gets one report of the whole instead of one per
 * bundle. Any thread. After {@link #closing} reports are written before the call returns.
 */
final class ReportLinks implements ReportSink, LeakSink {
    private static final Logger LOG = LoggerFactory.getLogger(ReportLinks.class);
    /**
     * A TRACK that has not come by then (an operation that broke) is not waited for.
     */
    private static final Duration PATIENCE = Duration.ofMinutes(5);

    /**
     * The report that a started operation is going to have.
     */
    static final class Expected {
        final Plan plan;
        final CompletableFuture<Optional<ReportRef>> report = new CompletableFuture<>();
        private final List<LeakReports.Key> leaks = new ArrayList<>();
        private String id;

        private Expected(Plan plan) {
            this.plan = plan;
        }

        private boolean whole() {
            return plan.all();
        }
    }

    private final Reports reports;
    private final LeakReports leaks;
    private final Function<Plan, List<Plan>> split;
    private final Tasks tasks;
    /**
     * The same plan object may be started more than once; each start waits for its own report, the first one first.
     */
    private final Map<Plan, Deque<Expected>> expected = new IdentityHashMap<>();
    /**
     * TRACK of a bundle gives its tickets and then its report, on one thread.
     */
    private final ThreadLocal<List<LeakReports.Key>> tracked = ThreadLocal.withInitial(ArrayList::new);
    private volatile boolean closing;

    ReportLinks(Reports reports, LeakReports leaks, Function<Plan, List<Plan>> split, Tasks tasks) {
        this.reports = reports;
        this.leaks = leaks;
        this.split = split;
        this.tasks = tasks;
    }

    void closing() {
        closing = true;
    }

    // ---- for the launcher ----

    Expected expect(Plan plan) {
        var made = new Expected(plan);
        synchronized (expected) {
            expected.computeIfAbsent(plan, key -> new ArrayDeque<>()).addLast(made);
        }
        return made;
    }

    /**
     * The operation is over, its TRACK may still come.
     *
     * @param result null when the operation was cancelled or broke
     */
    void finished(Expected wait, Result result) {
        if (result == null || !Launcher.touched(result)) {
            drop(wait);
            return;
        }
        var done = false;
        try {
            wholeReport(wait, result);
            tasks.asyncLater(PATIENCE, () -> drop(wait));
            done = true;
        } catch (Throwable t) {
            if (closing) LOG.debug("Nobody waits longer for a report", t);
            else LOG.warn("Nobody waits longer for a report", t);
            // at the end of PlugManX the TRACK comes on this thread
            done = closing && !wait.whole();
        } finally {
            if (!done) drop(wait);
        }
    }

    private void wholeReport(Expected wait, Result result) {
        if (wait.whole()) {
            var ref = write(wait.plan, result, List.of());
            List<LeakReports.Key> keys;
            synchronized (expected) {
                wait.id = ref.id();
                keys = List.copyOf(wait.leaks);
            }
            leaks.watch(ref.id(), keys);
            wait.report.complete(Optional.of(ref));
        }
    }

    private void drop(Expected wait) {
        synchronized (expected) {
            forget(wait);
        }
        wait.report.complete(Optional.empty());
    }

    /**
     * Under the lock.
     */
    private void forget(Expected wait) {
        expected.values().forEach(starts -> starts.remove(wait));
        expected.values().removeIf(Deque::isEmpty);
    }

    // ---- for the operations ----

    List<Plan> split(Plan plan) {
        var bundles = split.apply(plan);
        synchronized (expected) {
            var wait = expected.containsKey(plan) ? expected.get(plan).peekLast() : null;
            if (wait != null) bundles.stream().filter(bundle -> bundle != plan).forEach(bundle ->
                expected.computeIfAbsent(bundle, key -> new ArrayDeque<>()).addLast(wait));
        }
        return bundles;
    }

    @Override
    public void track(UnloadTicket ticket) {
        leaks.track(ticket).ifPresent(tracked.get()::add);
    }

    @Override
    public void write(Plan plan, Result result) {
        var keys = List.copyOf(tracked.get());
        tracked.remove();
        Expected wait;
        String id = null;
        synchronized (expected) {
            wait = expected.containsKey(plan) ? expected.get(plan).peekFirst() : null;
            if (wait != null && wait.whole()) {
                wait.leaks.addAll(keys);
                id = wait.id;
            }
        }
        if (wait != null && wait.whole()) {
            if (id != null) leaks.watch(id, keys);
            return;
        }
        var ref = write(plan, result, keys);
        if (wait == null) return;
        synchronized (expected) {
            forget(wait);
        }
        wait.report.complete(Optional.of(ref));
    }

    private ReportRef write(Plan plan, Result result, List<LeakReports.Key> keys) {
        if (closing) return watched(reports.writeNow(plan, result), keys);
        var ref = reports.write(plan, result);
        // the scheduler took no task: PlugManX is being disabled and close has not come yet
        if (ref.saved().isDone() && !ref.saved().getNow(true)) ref = reports.saveNow(ref);
        return watched(ref, keys);
    }

    private ReportRef watched(ReportRef ref, List<LeakReports.Key> keys) {
        leaks.watch(ref.id(), keys);
        return ref;
    }
}
