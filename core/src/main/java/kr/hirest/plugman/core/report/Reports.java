package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.util.Copies;
import kr.hirest.plugman.core.util.Files2;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The reports of finished operations: the last 20 in memory, every one in a text and a JSON file.
 *
 * <p>Threads: every method works on any thread and returns at once. Files are written, rewritten, read and pruned
 * one job after another on {@link Tasks#async} (see {@link ReportLane}), so no job sees a half-written file. Memory
 * is filled before the first byte is written, so {@link #last} still works when the disk does not. A problem never
 * reaches the caller, not an I/O error, not a scheduler that refuses the task, not an {@link Error} in a job: every
 * future completes (the {@code saved} future says false) and one line goes to the log until a write works again.
 *
 * <p>Ids and file names are in UTC and sort in the order of time; the text of a report shows the time of {@code zone}.
 */
public final class Reports {
    /**
     * How many reports stay in memory.
     */
    public static final int MEMORY = 20;

    private final ReportFiles files;
    private final ReportText text;
    private final ReportLane lane;
    private final InstantSource clock;
    private final Supplier<ConfigValues.Reports> limits;
    private final Consumer<Reason> log;
    private final ArrayDeque<Report> memory = new ArrayDeque<>();
    private Instant lastStamp = Instant.MIN;
    private final AtomicBoolean writeFailing = new AtomicBoolean();
    private final AtomicBoolean pruneFailing = new AtomicBoolean();

    /**
     * @param serverFolder the folder of the server; paths in the text are shown relative to it
     * @param folder       the {@code reports} folder; it is created at the first write
     * @param zone   decides the clock times in the text of a report
     * @param limits read at every prune, so a reloaded config counts
     * @param log    gets the line when writing fails
     */
    public Reports(Path serverFolder, Path folder, Tasks tasks, Messages messages, InstantSource clock, ZoneId zone,
                   Supplier<ConfigValues.Reports> limits, Consumer<Reason> log) {
        files = new ReportFiles(folder);
        text = new ReportText(messages, zone, serverFolder);
        lane = new ReportLane(tasks, this::writeProblem);
        this.clock = clock;
        this.limits = limits;
        this.log = log;
    }

    /**
     * Keeps the report in memory and writes it later.
     */
    public ReportRef write(Plan plan, Result result) {
        return submit(plan, result, false);
    }

    /**
     * Like {@link #write}, but the files are on disk when it returns. For the shutdown of PlugManX, when no task
     * runs any more; never on the main thread otherwise.
     */
    public ReportRef writeNow(Plan plan, Result result) {
        return submit(plan, result, true);
    }

    /**
     * Writes the files of a report that is in memory and could not be saved, on this thread, under the same id.
     *
     * @return the same report with a new {@code saved} future, or {@code ref} itself when memory no longer has it
     */
    public ReportRef saveNow(ReportRef ref) {
        Optional<Report> held;
        synchronized (memory) {
            held = memory.stream().filter(report -> report.id().equals(ref.id())).findFirst();
        }
        if (held.isEmpty()) return ref;
        var saved = new CompletableFuture<Boolean>();
        var names = new ReportFiles.Names(ref.id(), ref.json(), ref.text());
        lane.runNow(() -> saved.complete(store(held.get(), names)), () -> saved.complete(false));
        return new ReportRef(ref.id(), ref.text(), ref.json(), saved);
    }

    /**
     * Writes the leak verdicts into the report, in memory and in both files. A report that is no longer on disk
     * (pruned, or never saved) is not brought back.
     *
     * @return true when the files were rewritten
     */
    public CompletableFuture<Boolean> attachLeaks(String id, List<LeakNote> leaks) {
        var notes = Copies.list(leaks, "leaks");
        synchronized (memory) {
            var kept = new ArrayList<>(memory);
            memory.clear();
            for (var report : kept) memory.add(report.id().equals(id) ? report.withLeaks(notes) : report);
        }
        var done = new CompletableFuture<Boolean>();
        lane.enqueue(() -> done.complete(io(() -> rewrite(id, notes))), () -> done.complete(false));
        return done;
    }

    /**
     * Newest first, from memory only.
     */
    public List<Report> last(int count) {
        synchronized (memory) {
            return memory.stream().limit(Math.max(0, count)).toList();
        }
    }

    /**
     * From memory, else from the files. Empty for an unknown id, an id of the wrong format, a damaged file and a file
     * too large to be a report.
     */
    public CompletableFuture<Optional<Report>> byId(String id) {
        synchronized (memory) {
            for (var report : memory)
                if (report.id().equals(id)) return CompletableFuture.completedFuture(Optional.of(report));
        }
        var done = new CompletableFuture<Optional<Report>>();
        lane.enqueue(() -> done.complete(readFile(id)), () -> done.complete(Optional.empty()));
        return done;
    }

    /**
     * Newest first. Memory holds every plugin of an operation; older reports are found on disk only by the plugin
     * the operation was about (the first target of several), which is part of the file name.
     */
    public CompletableFuture<List<Report>> byPlugin(PluginId plugin, int limit) {
        var found = new ArrayList<Report>();
        synchronized (memory) {
            memory.stream().filter(report -> report.involves(plugin)).limit(Math.max(0, limit)).forEach(found::add);
        }
        if (found.size() >= limit) return CompletableFuture.completedFuture(List.copyOf(found));
        var done = new CompletableFuture<List<Report>>();
        lane.enqueue(() -> done.complete(older(plugin, limit, found)), () -> done.complete(List.copyOf(found)));
        return done;
    }

    /**
     * Removes the reports beyond the limits of the config.
     */
    public void prune() {
        lane.enqueue(this::pruneQuietly, () -> {
        });
    }

    /**
     * Does on this thread what still waits for the file lane, for the shutdown of PlugManX. Waits at most that long for
     * a job that runs elsewhere.
     *
     * @return false when it did not get its turn in time
     */
    public boolean flush(Duration limit) {
        return lane.flush(limit);
    }

    // ---- writing ----

    private ReportRef submit(Plan plan, Result result, boolean now) {
        Report report;
        ReportFiles.Names names;
        synchronized (memory) {
            var stamp = result.at().truncatedTo(ChronoUnit.MILLIS);
            // ids are file names and the key of every lookup, so no two reports share a millisecond, not even
            // across a restart or a clock that was set back
            if (!stamp.isAfter(lastStamp)) stamp = lastStamp.plusMillis(1);
            while (files.taken(stamp)) stamp = stamp.plusMillis(1);
            lastStamp = stamp;
            names = files.names(stamp, result.op(), Report.subject(plan, result));
            report = new Report(names.id(), plan, result, List.of());
            memory.addFirst(report);
            while (memory.size() > MEMORY) memory.removeLast();
        }
        var saved = new CompletableFuture<Boolean>();
        Runnable job = () -> saved.complete(store(report, names));
        Runnable abandon = () -> saved.complete(false);
        if (now) lane.runNow(job, abandon);
        else lane.enqueue(job, abandon);
        return new ReportRef(report.id(), names.text(), names.json(), saved);
    }

    private boolean store(Report report, ReportFiles.Names names) {
        var written = io(() -> {
            Files2.writeUnique(names.json(), ReportJson.write(report));
            Files2.writeUnique(names.text(), text.plain(report));
            return true;
        });
        if (written) pruneQuietly();
        return written;
    }

    private boolean rewrite(String id, List<LeakNote> notes) throws Exception {
        var names = files.namesOf(id);
        if (names.isEmpty()) return false;
        var updated = ReportJson.read(ReportFiles.read(names.get().json())).withLeaks(notes);
        Files2.writeUnique(names.get().json(), ReportJson.write(updated));
        Files2.writeUnique(names.get().text(), text.plain(updated));
        return true;
    }

    /**
     * A prune that fails after a good write is not a failed write: it has its own line, once until it works again.
     */
    private void pruneQuietly() {
        try {
            var limit = limits.get();
            files.prune(limit.keepCount(), limit.keepDays(), clock.instant());
            pruneFailing.set(false);
        } catch (Throwable problem) {
            if (pruneFailing.compareAndSet(false, true))
                log.accept(Reason.of(MessageKey.REPORT_PRUNE_FAILED, problem.toString()));
        }
    }

    // ---- reading ----

    private Optional<Report> readFile(String id) {
        try {
            var names = files.namesOf(id);
            return names.isPresent() ? Optional.of(ReportJson.read(ReportFiles.read(names.get().json()))) : Optional.empty();
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private List<Report> older(PluginId plugin, int limit, List<Report> found) {
        var known = new HashSet<String>();
        found.forEach(report -> known.add(report.id()));
        var name = ReportFiles.safe(plugin.name());
        try {
            for (var entry : files.list()) {
                if (found.size() >= limit) break;
                if (known.contains(entry.id()) || !ReportFiles.filedUnder(entry.subject(), name)) continue;
                try {
                    var report = ReportJson.read(ReportFiles.read(entry.json()));
                    if (report.involves(plugin)) found.add(report);
                } catch (Exception e) {
                    // a damaged or oversized file is skipped
                }
            }
        } catch (Exception e) {
            // the folder cannot be listed: memory is all there is
        }
        return List.copyOf(found);
    }

    // ---- problems ----

    /**
     * Runs file work; false and one log line (until a job works again) when it throws anything. Only on the lane.
     */
    private boolean io(Callable<Boolean> job) {
        try {
            var result = job.call();
            writeFailing.set(false);
            return result;
        } catch (Throwable problem) {
            writeProblem(problem);
            return false;
        }
    }

    private void writeProblem(Throwable problem) {
        if (writeFailing.compareAndSet(false, true))
            log.accept(new Reason(MessageKey.REPORT_WRITE_FAILED, List.of(String.valueOf(problem))));
    }
}
