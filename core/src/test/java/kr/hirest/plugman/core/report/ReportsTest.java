package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.testkit.FakePlatform;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static kr.hirest.plugman.core.report.ReportFixtures.ZONE;
import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static kr.hirest.plugman.core.report.ReportFixtures.plan;
import static kr.hirest.plugman.core.report.ReportFixtures.result;
import static kr.hirest.plugman.core.report.ReportFixtures.timing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportsTest {
    @TempDir
    Path root;
    FakePlatform platform;
    Path folder;
    final List<Reason> log = new ArrayList<>();
    final AtomicReference<ConfigValues.Reports> limits = new AtomicReference<>(new ConfigValues.Reports(200, 30));
    Reports reports;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        folder = root.resolve("plugins/PlugManX/reports");
        reports = newReports();
    }

    private Reports newReports() {
        var messages = new Messages(root.resolve("messages"), platform.clock(), reason -> {
        });
        return new Reports(root, folder, platform.tasks(), messages, platform.clock(), ZONE, limits::get, log::add);
    }

    private static Report sample(String plugin, Instant at) {
        var plan = plan(Op.RELOAD, false, List.of(plugin), List.of(plugin));
        return new Report("x", plan, result(Op.RELOAD, at, List.of(timing(Step.LOAD, plugin, 2_000_000))), List.of());
    }

    private ReportRef write(Report report) {
        return reports.write(report.plan(), report.result());
    }

    private List<Path> files(String extension) throws IOException {
        if (!Files.isDirectory(folder)) return List.of();
        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(path -> path.getFileName().toString().endsWith(extension)).sorted().toList();
        }
    }

    private static void deleteTree(Path path) throws IOException {
        try (Stream<Path> all = Files.walk(path)) {
            for (var entry : all.sorted(Comparator.reverseOrder()).toList()) Files.delete(entry);
        }
    }

    // ---- writing ----

    @Test
    void theMemoryIsFilledAtOnceAndTheFilesComeFromAnAsyncTask() throws Exception {
        var report = ReportFixtures.success();
        var ref = platform.tasks().callMain(() -> write(report));
        assertEquals("20261130-063012-417", ref.id());
        assertEquals(1, reports.last(5).size());
        assertFalse(Files.exists(folder), "nothing is written on the calling thread");
        assertFalse(ref.saved().isDone());
        platform.tasks().runAsync();
        assertTrue(ref.saved().join());
        assertEquals(folder.resolve("2026-11-30/063012-417-reload-Foo.txt"), ref.text());
        assertEquals(folder.resolve("2026-11-30/063012-417-reload-Foo.json"), ref.json());
        assertTrue(Files.exists(ref.text()) && Files.exists(ref.json()));
        assertEquals(report.id(), ref.id());
    }

    @Test
    void theFilesHoldTheTextAndTheJson() throws IOException {
        var report = ReportFixtures.success();
        var ref = write(report);
        platform.tasks().runAsync();
        assertEquals(new ReportText(new Messages(root.resolve("m"), platform.clock(), r -> {
        }), ZONE, root).plain(report), Files.readString(ref.text()));
        assertEquals(report, ReportJson.read(Files.readString(ref.json())));
    }

    @Test
    void writeNowHasWrittenWhenItReturns() {
        var ref = reports.writeNow(ReportFixtures.success().plan(), ReportFixtures.success().result());
        assertTrue(ref.saved().isDone());
        assertTrue(Files.exists(ref.json()) && Files.exists(ref.text()));
    }

    @Test
    void twoReportsInOneMillisecondGetTwoIds() {
        var first = write(ReportFixtures.success());
        var second = write(ReportFixtures.success());
        platform.tasks().runAsync();
        assertEquals("20261130-063012-417", first.id());
        assertEquals("20261130-063012-418", second.id());
        assertEquals(2, reports.last(5).size());
        assertTrue(Files.exists(second.json()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Foo", "a/b", "a\\b:c*?", "..", ".", "a b", "한글플러그인", "CON", "NUL", "com1.txt", "x y/../z", "a\u0000b",
        "<script>", "Trailing.", "emoji-😀"})
    void anyPluginNameMakesASafeFileName(String name) throws IOException {
        var ref = write(sample(name, ReportFixtures.AT));
        platform.tasks().runAsync();
        assertTrue(ref.saved().join(), name);
        assertEquals(folder, ref.json().getParent().getParent(), "inside the reports folder: " + name);
        var fileName = ref.json().getFileName().toString();
        assertTrue(Pattern.matches("\\d{6}-\\d{3}-reload-[\\p{L}\\p{N}_+-]+\\.json", fileName), fileName);
        assertEquals(name, ReportJson.read(Files.readString(ref.json())).plan().loadOrder().getFirst().name());
    }

    @Test
    void aVeryLongNameIsCutByBytes() {
        var ref = write(sample("한".repeat(200), ReportFixtures.AT));
        platform.tasks().runAsync();
        assertTrue(ref.saved().join());
        assertTrue(ref.json().getFileName().toString().getBytes(StandardCharsets.UTF_8).length < 100);
        assertEquals("all", ReportFiles.safe("all"));
        assertEquals("_", ReportFiles.safe("///"));
    }

    @Test
    void allOperationsAreFiledUnderAll() {
        var report = new Report("x", plan(Op.RELOAD, true, List.of("B", "A"), List.of("A", "B")),
            result(Op.RELOAD, ReportFixtures.AT, List.of()), List.of());
        assertTrue(write(report).json().getFileName().toString().endsWith("-reload-all.json"));
    }

    // ---- memory and reading ----

    @Test
    void memoryKeepsTheNewestTwenty() {
        var ids = new ArrayList<String>();
        for (var i = 0; i < 25; i++) ids.add(write(sample("P" + i, ReportFixtures.AT.plusSeconds(i))).id());
        var last = reports.last(100);
        assertEquals(20, last.size());
        assertEquals(ids.get(24), last.getFirst().id());
        assertEquals(ids.get(5), last.getLast().id());
        assertEquals(3, reports.last(3).size());
        assertEquals(0, reports.last(0).size());
    }

    @Test
    void anIdIsFoundInMemoryAndAfterARestart() throws Exception {
        var ref = write(ReportFixtures.success());
        assertEquals(ReportFixtures.success().result(), reports.byId(ref.id()).join().orElseThrow().result(), "memory: no task needed");
        platform.tasks().runAsync();
        var restarted = newReports();
        var found = restarted.byId(ref.id());
        assertFalse(found.isDone(), "reading is a task");
        platform.tasks().runAsync();
        assertEquals(ReportFixtures.success().plan(), found.join().orElseThrow().plan());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "../../etc/passwd", "20261130-063012-999", "99999999-999999-999", "20261130-063012-417/../x", "x", "20261130-063012-4170"})
    void anUnknownOrMalformedIdIsEmptyAndCannotLeaveTheFolder(String id) {
        write(ReportFixtures.success());
        platform.tasks().runAsync();
        var found = newReports().byId(id);
        platform.tasks().runAsync();
        assertTrue(found.join().isEmpty(), id);
    }

    @Test
    void aDamagedFileIsEmptyNotAnError() throws IOException {
        var ref = write(ReportFixtures.success());
        platform.tasks().runAsync();
        Files.writeString(ref.json(), "{\"schema\":1");
        var found = newReports().byId(ref.id());
        platform.tasks().runAsync();
        assertTrue(found.join().isEmpty());
    }

    @Test
    void byPluginTakesMemoryFirstThenTheFilesAndSkipsRepeats() {
        for (var i = 0; i < 4; i++) write(sample(i % 2 == 0 ? "Foo" : "Bar", ReportFixtures.AT.plusSeconds(i)));
        platform.tasks().runAsync();
        var restarted = newReports();
        write2(restarted, sample("Foo", ReportFixtures.AT.plusSeconds(10)));
        var found = restarted.byPlugin(id("foo"), 10);
        platform.tasks().runAsync();
        var ids = found.join().stream().map(Report::id).toList();
        assertEquals(3, ids.size());
        assertEquals(ids.stream().sorted(Comparator.reverseOrder()).toList(), ids, "newest first");
        assertEquals(3, ids.stream().distinct().count());
        assertEquals(1, restarted.byPlugin(id("Foo"), 1).join().size(), "enough from memory needs no task");
    }

    @Test
    void aMemberOfTheBundleIsFoundInMemory() {
        var report = ReportFixtures.success();
        write(report);
        var bar = reports.byPlugin(id("bar"), 5);
        var nobody = reports.byPlugin(id("Nobody"), 5);
        platform.tasks().runAsync();
        assertEquals(1, bar.join().size());
        assertEquals(0, nobody.join().size());
    }

    private static void write2(Reports target, Report report) {
        target.write(report.plan(), report.result());
    }

    // ---- leaks ----

    @Test
    void theLeakStateIsRewrittenOnceInMemoryAndInBothFiles() throws IOException {
        var ref = write(ReportFixtures.success());
        platform.tasks().runAsync();
        var notes = List.of(new LeakNote(id("Foo"), "1.0", LeakNote.Verdict.SUSPECT, 600, List.of(new Holder("static field", "Api.X", true))));
        var done = reports.attachLeaks(ref.id(), notes);
        assertEquals(notes, reports.last(1).getFirst().leaks(), "memory at once");
        platform.tasks().runAsync();
        assertTrue(done.join());
        assertEquals(notes, ReportJson.read(Files.readString(ref.json())).leaks());
        assertTrue(Files.readString(ref.text()).contains("Api.X"));
        try (Stream<Path> day = Files.list(ref.json().getParent())) {
            assertEquals(List.of(), day.filter(path -> path.toString().endsWith(".tmp")).toList());
        }
    }

    @Test
    void aLeakStateQueuedRightAfterTheWriteLandsAfterIt() throws IOException {
        var ref = write(ReportFixtures.success());
        var done = reports.attachLeaks(ref.id(), List.of(new LeakNote(id("Foo"), "1.0", LeakNote.Verdict.COLLECTED, 12, List.of())));
        platform.tasks().runAsync();
        assertTrue(done.join());
        assertEquals(1, ReportJson.read(Files.readString(ref.json())).leaks().size());
    }

    @Test
    void aReportThatIsGoneIsNotBroughtBack() throws IOException {
        var ref = write(ReportFixtures.success());
        platform.tasks().runAsync();
        Files.delete(ref.json());
        Files.delete(ref.text());
        var done = reports.attachLeaks(ref.id(), List.of());
        platform.tasks().runAsync();
        assertFalse(done.join());
        assertFalse(Files.exists(ref.json()) || Files.exists(ref.text()));
        assertEquals(List.of(), log, "that is not an error");
    }

    @Test
    void anUnknownReportIsFalse() {
        var done = reports.attachLeaks("20200101-000000-000", List.of());
        platform.tasks().runAsync();
        assertFalse(done.join());
    }

    // ---- prune ----

    @Test
    void onlyTheNewestReportsBeyondTheCountAreKept() throws IOException {
        limits.set(new ConfigValues.Reports(3, 0));
        var ids = new ArrayList<String>();
        for (var i = 0; i < 6; i++) ids.add(write(sample("P" + i, ReportFixtures.AT.plusSeconds(i))).id());
        platform.tasks().runAsync();
        assertEquals(3, files(".json").size());
        assertEquals(3, files(".txt").size(), "a report is both files");
        var kept = files(".json").stream().map(path -> path.getFileName().toString()).toList();
        assertTrue(kept.stream().allMatch(name -> name.contains("-P3") || name.contains("-P4") || name.contains("-P5")), kept.toString());
        assertEquals(ids.get(5), reports.last(1).getFirst().id(), "memory is not pruned by the files");
    }

    @Test
    void reportsOlderThanTheDaysAreRemovedByTheirNameNotTheirFileTime() throws IOException {
        limits.set(new ConfigValues.Reports(200, 0));
        var now = platform.clock().instant();
        var old = write(sample("Old", now.minus(Duration.ofDays(40))));
        var fresh = write(sample("Fresh", now.minus(Duration.ofDays(1))));
        platform.tasks().runAsync();
        assertTrue(Files.exists(old.json()) && Files.exists(fresh.json()));
        Files.setLastModifiedTime(old.json(), java.nio.file.attribute.FileTime.from(now));
        limits.set(new ConfigValues.Reports(200, 30));
        reports.prune();
        platform.tasks().runAsync();
        assertFalse(Files.exists(old.json()) || Files.exists(old.text()));
        assertFalse(Files.exists(old.json().getParent()), "the empty day folder goes too");
        assertTrue(Files.exists(fresh.json()) && Files.exists(fresh.text()));
    }

    @Test
    void zeroTurnsALimitOff() throws IOException {
        limits.set(new ConfigValues.Reports(0, 0));
        var now = platform.clock().instant();
        for (var i = 0; i < 5; i++) write(sample("P" + i, now.minus(Duration.ofDays(400 + i))));
        platform.tasks().runAsync();
        assertEquals(5, files(".json").size());
    }

    @Test
    void onlyFilesWithOurNameAreEverTouched() throws IOException {
        limits.set(new ConfigValues.Reports(1, 1));
        var day = Files.createDirectories(folder.resolve("2026-11-30"));
        var foreign = new ArrayList<Path>();
        for (var name : List.of("notes.txt", "153012-417-reload-Foo bar.txt", "153012-418-reload-X.json.tmp", "random.json",
            "153012-419-restart-Foo.json.bak", "153012-420-explode-Foo.json", "15301-421-reload-Foo.json"))
            foreign.add(Files.writeString(day.resolve(name), "keep me"));
        foreign.add(Files.writeString(Files.createDirectories(folder.resolve("backup")).resolve("153012-417-reload-Foo.json"), "keep me"));
        foreign.add(Files.writeString(Files.createDirectories(folder.resolve("2026-13-45")).resolve("153012-417-reload-Foo.json"), "keep me"));
        foreign.add(Files.writeString(Files.createDirectories(folder.resolve("2026-11-3x")).resolve("153012-417-reload-Foo.json"), "keep me"));
        var older = Files.writeString(Files.createDirectories(folder.resolve("2026-11-29")).resolve("100000-000-reload-Old.json"), "{}");
        var oldest = Files.writeString(folder.resolve("2026-11-29/090000-000-reload-Older.txt"), "text");
        var ref = reports.writeNow(ReportFixtures.success().plan(), ReportFixtures.success().result());
        assertTrue(ref.saved().join());
        for (var path : foreign) assertEquals("keep me", Files.readString(path), path.toString());
        assertFalse(Files.exists(older) || Files.exists(oldest), "ours and over the limit");
        assertFalse(Files.exists(folder.resolve("2026-11-29")));
        assertTrue(Files.exists(ref.json()));
    }

    @Test
    void aSymbolicLinkIsNotFollowed() throws IOException {
        limits.set(new ConfigValues.Reports(1, 0));
        var outside = Files.createDirectories(root.resolve("outside"));
        var victim = Files.writeString(outside.resolve("000001-000-reload-Foo.json"), "keep me");
        Files.createDirectories(folder);
        try {
            Files.createSymbolicLink(folder.resolve("2026-01-01"), outside);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            return; // the system does not allow links for this user
        }
        reports.writeNow(ReportFixtures.success().plan(), ReportFixtures.success().result());
        assertEquals("keep me", Files.readString(victim));
    }

    // ---- errors ----

    @Test
    void anIoErrorNeverBreaksTheOperationAndIsLoggedOnce() throws IOException {
        Files.createDirectories(folder.getParent());
        Files.writeString(folder, "I am a file where the folder should be");
        var first = write(ReportFixtures.success());
        var second = write(sample("Bar", ReportFixtures.AT.plusSeconds(1)));
        platform.tasks().runAsync();
        assertFalse(first.saved().join());
        assertFalse(second.saved().join());
        assertEquals(2, reports.last(5).size(), "memory still has them");
        assertEquals(1, log.size());
        assertEquals(MessageKey.REPORT_WRITE_FAILED, log.getFirst().key());

        Files.delete(folder);
        var good = write(sample("Baz", ReportFixtures.AT.plusSeconds(2)));
        platform.tasks().runAsync();
        assertTrue(good.saved().join());
        assertEquals(1, files(".json").size());
        assertEquals(1, log.size(), "a write that works logs nothing");

        deleteTree(folder);
        Files.writeString(folder, "broken again");
        var bad = write(sample("Qux", ReportFixtures.AT.plusSeconds(3)));
        platform.tasks().runAsync();
        assertFalse(bad.saved().join());
        assertEquals(2, log.size(), "a new failure after a success is a new line");
    }

    @Test
    void anIoErrorOnTheLeakRewriteAndOnReadingIsHandled() throws IOException {
        var ref = write(ReportFixtures.success());
        platform.tasks().runAsync();
        Files.writeString(ref.json(), "damaged");
        var done = reports.attachLeaks(ref.id(), List.of());
        platform.tasks().runAsync();
        assertFalse(done.join());
        assertEquals(1, log.size());
    }
}
