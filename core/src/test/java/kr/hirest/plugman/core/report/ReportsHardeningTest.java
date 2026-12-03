package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.testkit.FakePlatform;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static kr.hirest.plugman.core.report.ReportFixtures.ZONE;
import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static kr.hirest.plugman.core.report.ReportFixtures.plan;
import static kr.hirest.plugman.core.report.ReportFixtures.result;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the independent review of the report package found: a lane that must not die, files that must be read with
 * a cap, lookups that must match what was filed, and names that must not depend on the wall clock of a zone.
 */
class ReportsHardeningTest {
    private static final ConfigValues.Reports LIMITS = new ConfigValues.Reports(200, 30);

    /**
     * Tasks that fail to schedule when told to.
     */
    private static final class FlakyTasks implements Tasks {
        private final Tasks real;
        final AtomicBoolean failing = new AtomicBoolean();

        FlakyTasks(Tasks real) {
            this.real = real;
        }

        @Override
        public void main(Runnable r) {
            real.main(r);
        }

        @Override
        public void async(Runnable r) {
            if (failing.get()) throw new IllegalStateException("the plugin is disabled");
            real.async(r);
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            real.asyncLater(d, r);
        }

        @Override
        public boolean onMain() {
            return real.onMain();
        }
    }

    @TempDir
    Path root;
    FakePlatform platform;
    Path folder;
    final List<Reason> log = new ArrayList<>();
    Reports reports;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        folder = root.resolve("plugins/PlugManX/reports");
        reports = reports(platform.tasks(), () -> LIMITS, ZONE);
    }

    private Reports reports(Tasks tasks, Supplier<ConfigValues.Reports> limits, ZoneId zone) {
        var messages = new Messages(root.resolve("messages"), platform.clock(), reason -> {
        });
        return new Reports(root, folder, tasks, messages, platform.clock(), zone, limits, log::add);
    }

    private Reports restarted() {
        return reports(platform.tasks(), () -> LIMITS, ZONE);
    }

    private static Report sample(String plugin, Instant at) {
        var plan = plan(Op.RELOAD, false, List.of(plugin), List.of(plugin));
        return new Report("x", plan, result(Op.RELOAD, at, List.of()), List.of());
    }

    private static ReportRef write(Reports target, Report report) {
        return target.write(report.plan(), report.result());
    }

    private void runAsync() {
        platform.tasks().runAsync();
    }

    private List<Path> files(String extension) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(path -> path.getFileName().toString().endsWith(extension)).sorted().toList();
        }
    }

    // ---- finding 2: a scheduler that throws ----

    @Test
    void aSchedulerThatThrowsNeverReachesTheCallerAndDoesNotKillTheLane() {
        var flaky = new FlakyTasks(platform.tasks());
        var target = reports(flaky, () -> LIMITS, ZONE);
        flaky.failing.set(true);
        var first = assertDoesNotThrow(() -> write(target, ReportFixtures.success()));
        assertTrue(first.saved().isDone(), "the future completes");
        assertFalse(first.saved().join());
        var leaks = assertDoesNotThrow(() -> target.attachLeaks(first.id(), List.of()));
        assertTrue(leaks.isDone());
        var found = assertDoesNotThrow(() -> target.byPlugin(id("Nobody"), 5));
        assertTrue(found.isDone());
        assertEquals(List.of(), found.join());
        assertEquals(1, log.size(), "one line, not one per call");
        assertEquals(MessageKey.REPORT_WRITE_FAILED, log.getFirst().key());
        assertEquals(1, target.last(5).size(), "memory has it");

        flaky.failing.set(false);
        var second = write(target, sample("Bar", ReportFixtures.AT.plusSeconds(1)));
        runAsync();
        assertTrue(second.saved().isDone(), "the lane works again");
        assertTrue(second.saved().join());
    }

    // ---- finding 3: an Error in a lane job, files without a size ----

    @Test
    void anErrorInTheWorkAfterTheWriteStillCompletesTheFutureAndKeepsTheLane() {
        var explode = new AtomicBoolean(true);
        var target = reports(platform.tasks(), () -> {
            if (explode.get()) throw new StackOverflowError();
            return LIMITS;
        }, ZONE);
        var ref = write(target, ReportFixtures.success());
        try {
            runAsync();
        } catch (Throwable handedToTheTestByTheFakeTasks) {
            // a real scheduler would lose it
        }
        assertTrue(ref.saved().isDone(), "the future completes");
        assertTrue(ref.saved().join(), "the files were written");
        assertEquals(1, log.size());
        explode.set(false);
        var next = write(target, sample("Bar", ReportFixtures.AT.plusSeconds(1)));
        runAsync();
        assertTrue(next.saved().join());
    }

    @Test
    void aReportFileOverFourMegabytesIsNotRead() throws IOException {
        var ref = write(reports, ReportFixtures.success());
        runAsync();
        var json = Files.readString(ref.json());
        Files.writeString(ref.json(), json + " ".repeat(4 * 1024 * 1024 + 1));
        var big = restarted();
        var found = big.byId(ref.id());
        var leaks = big.attachLeaks(ref.id(), List.of());
        runAsync();
        assertTrue(found.isDone());
        assertTrue(found.join().isEmpty(), "too large for a report");
        assertFalse(leaks.join());
        Files.writeString(ref.json(), json + " ".repeat(1024));
        var small = restarted().byId(ref.id());
        runAsync();
        assertTrue(small.join().isPresent(), "a report with some padding is still read");
    }

    @Test
    void reasonsNestedMoreThanEightDeepAreRefused() {
        var base = ReportFixtures.success();
        var nine = chain(9);
        var ten = chain(10);
        assertEquals(nine, ReportJson.read(ReportJson.write(withRefusal(base, nine))).plan().refusal().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read(ReportJson.write(withRefusal(base, ten))));
    }

    private static Reason chain(int levels) {
        var reason = Reason.of(MessageKey.REFUSED_NOT_FOUND, "Foo");
        for (var i = 1; i < levels; i++) reason = Reason.of(MessageKey.SKIP_REFUSED, reason);
        return reason;
    }

    private static Report withRefusal(Report base, Reason refusal) {
        var plan = base.plan();
        var changed = new Plan(plan.op(), plan.targets(), plan.all(), plan.options(), plan.unloadOrder(), plan.loadOrder(), plan.jars(),
            plan.findings(), List.<Skip>of(), List.of(), Optional.of(refusal), plan.fingerprint());
        return new Report(base.id(), changed, base.result(), List.of());
    }

    // ---- finding 4: byPlugin on disk ----

    private static Plan severalTargets() {
        var base = plan(Op.RELOAD, false, List.of("Foo", "Bar"), List.of("Foo", "Bar"));
        return new Plan(base.op(), List.of(id("Foo"), id("Bar")), false, base.options(), base.unloadOrder(), base.loadOrder(), base.jars(),
            base.findings(), base.skipped(), base.risks(), base.refusal(), base.fingerprint());
    }

    @Test
    void aReportOfSeveralTargetsIsFoundByItsFirstTargetAfterARestart() {
        var several = severalTargets();
        reports.write(several, result(Op.RELOAD, ReportFixtures.AT, List.of()));
        runAsync();
        var after = restarted();
        var found = after.byPlugin(id("Foo"), 5);
        var nobody = after.byPlugin(id("Nobody"), 5);
        runAsync();
        assertEquals(1, found.join().size());
        assertEquals(0, nobody.join().size());
    }

    @Test
    void namesThatSanitiseTheSameAreNotMixedUp() {
        write(reports, sample("a_b", ReportFixtures.AT));
        runAsync();
        var after = restarted();
        var dotted = after.byPlugin(id("a.b"), 5);
        var exact = after.byPlugin(id("a_b"), 5);
        runAsync();
        assertEquals(List.of(), dotted.join());
        assertEquals(1, exact.join().size());
    }

    @Test
    void aPluginNamedAllDoesNotGetTheWholeServerReports() {
        var whole = new Report("x", plan(Op.RELOAD, true, List.of("B", "A"), List.of("A", "B")),
            result(Op.RELOAD, ReportFixtures.AT, List.of()), List.of());
        write(reports, whole);
        runAsync();
        var found = restarted().byPlugin(id("all"), 5);
        runAsync();
        assertEquals(List.of(), found.join());
    }

    // ---- finding 8: names in UTC, collisions ----

    @Test
    void theHourThatRepeatsWhenTheClockGoesBackMakesTwoReportsNotOne() throws IOException {
        var target = reports(platform.tasks(), () -> new ConfigValues.Reports(200, 0), ZoneId.of("America/New_York"));
        var first = write(target, sample("Foo", Instant.parse("2026-11-01T05:30:00Z")));
        var second = write(target, sample("Foo", Instant.parse("2026-11-01T06:30:00Z")));
        runAsync();
        assertNotEquals(first.id(), second.id());
        assertNotEquals(first.json(), second.json());
        assertEquals(2, files(".json").size());
        assertTrue(first.id().compareTo(second.id()) < 0, "ids sort in time order");
    }

    @Test
    void pruneRemovesTheOlderReportOfARepeatedHour() throws IOException {
        var target = reports(platform.tasks(), () -> new ConfigValues.Reports(1, 0), ZoneId.of("America/New_York"));
        var first = write(target, sample("Foo", Instant.parse("2026-11-01T05:30:00Z")));
        var second = write(target, sample("Foo", Instant.parse("2026-11-01T06:30:00Z")));
        runAsync();
        assertNotEquals(first.json(), second.json());
        assertEquals(List.of(second.json()), files(".json"));
    }

    @Test
    void aReportFiledAtTheSameMomentAfterARestartKeepsTheOldOne() throws IOException {
        var first = write(reports, ReportFixtures.success());
        runAsync();
        var after = restarted();
        var second = write(after, sample("Foo", ReportFixtures.AT));
        runAsync();
        assertNotEquals(first.id(), second.id());
        assertNotEquals(first.json(), second.json());
        assertEquals(2, files(".json").size());
        assertEquals(ReportFixtures.success().plan(), ReportJson.read(Files.readString(first.json())).plan(), "the old report is as it was");
        var again = restarted().byId(second.id());
        runAsync();
        assertEquals(second.id(), again.join().orElseThrow().id());
    }

    // ---- finding 9: only regular files ----

    @Test
    void aDirectoryWithTheNameOfAReportIsNotAReport() throws IOException {
        var ref = write(reports, ReportFixtures.success());
        runAsync();
        Files.delete(ref.json());
        Files.createDirectory(ref.json());
        var after = restarted();
        var done = after.attachLeaks(ref.id(), List.of());
        var found = after.byId(ref.id());
        runAsync();
        assertFalse(done.join());
        assertTrue(found.join().isEmpty());
        assertEquals(List.of(), log, "nothing was tried, so nothing failed");
    }

    // ---- finding 10: temporary files, prune failures ----

    @Test
    void aStaleTemporaryFileOfOursIsPrunedAndAForeignOneIsNot() throws IOException {
        var day = Files.createDirectories(folder.resolve("2026-11-30"));
        var stale = Files.writeString(day.resolve("063012-417-reload-Foo.json.k3j9a1-b2c3.tmp"), "half");
        var staleText = Files.writeString(day.resolve("063012-417-reload-Foo.txt.k3j9a1-b2c4.tmp"), "half");
        var foreign = Files.writeString(day.resolve("notes.json.k3j9a1-b2c3.tmp"), "mine");
        var other = Files.createDirectories(folder.resolve("2026-11-29"));
        var onlyStale = Files.writeString(other.resolve("063012-417-reload-Foo.json.k3j9a1-b2c5.tmp"), "half");
        reports.prune();
        runAsync();
        assertFalse(Files.exists(stale) || Files.exists(staleText) || Files.exists(onlyStale));
        assertEquals("mine", Files.readString(foreign), "a foreign file is never touched");
        assertFalse(Files.exists(other), "a day folder with nothing left goes");
        assertTrue(Files.exists(day), "and one with a foreign file stays");
    }

    @Test
    void aPruneThatFailsAfterAGoodWriteIsNotAWriteFailureAndIsLoggedOnce() {
        var target = reports(platform.tasks(), () -> {
            throw new IllegalStateException("limits are broken");
        }, ZONE);
        var first = write(target, ReportFixtures.success());
        var second = write(target, sample("Bar", ReportFixtures.AT.plusSeconds(1)));
        runAsync();
        assertTrue(first.saved().join());
        assertTrue(second.saved().join());
        assertEquals(1, log.size(), "one line for the prune, not one per write");
        assertEquals(MessageKey.REPORT_PRUNE_FAILED, log.getFirst().key());
    }

    // ---- finding 11: an id with a day that does not exist ----

    @Test
    void anIdWithAnImpossibleDateIsNotMovedToAnotherDay() {
        var ref = write(reports, sample("Foo", Instant.parse("2026-02-28T10:00:00.123Z")));
        runAsync();
        var impossible = ref.id().replace("20260228", "20260231");
        assertNotEquals(ref.id(), impossible);
        var found = restarted().byId(impossible);
        runAsync();
        assertTrue(found.join().isEmpty());
    }

    @Test
    void aDayFolderThatIsNotADateIsNotListed() throws IOException {
        var ref = write(reports, sample("Foo", Instant.parse("2026-02-28T10:00:00.123Z")));
        runAsync();
        var odd = Files.createDirectories(folder.resolve("2026-02-31"));
        Files.copy(ref.json(), odd.resolve(ref.json().getFileName()));
        var found = restarted().byPlugin(id("Foo"), 5);
        runAsync();
        assertEquals(1, found.join().size(), "only the real day");
    }
}
