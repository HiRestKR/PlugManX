package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.testkit.VirtualClock;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static kr.hirest.plugman.core.report.ReportFixtures.code;
import static kr.hirest.plugman.core.report.ReportFixtures.golden;
import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static kr.hirest.plugman.core.report.ReportFixtures.plan;
import static kr.hirest.plugman.core.report.ReportFixtures.result;
import static kr.hirest.plugman.core.report.ReportFixtures.timing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportTextTest {
    @org.junit.jupiter.api.Test
    void aResidueOfAFailureIsSaidOnce() {
        var base = ReportFixtures.success();
        var r = base.result();
        var failure = new kr.hirest.plugman.core.model.Failure(kr.hirest.plugman.core.model.Step.CLEAN, new kr.hirest.plugman.core.model.PluginId("Foo"),
            "why", java.util.List.of("left"), java.util.Optional.empty());
        var result = new kr.hirest.plugman.core.model.Result(r.op(), false, r.outcomes(), r.skipped(), false, java.util.List.of(failure), r.timings(),
            r.cleaned(), java.util.List.of("left", "other"), r.notApplied(), 0, 0, r.at());
        var text = text().plain(new Report(base.id(), base.plan(), result, base.leaks()));
        assertEquals(1, text.lines().filter("남음: left"::equals).count(), text);
        assertEquals(1, text.lines().filter("남음: other"::equals).count(), text);
    }

    static final Path SERVER = Path.of("server").toAbsolutePath();

    @TempDir
    Path folder;

    private ReportText text() {
        return new ReportText(new Messages(folder, new VirtualClock(), reason -> {
        }), ReportFixtures.ZONE, SERVER);
    }

    private static Report report(List<StepTiming> timings) {
        return new Report("20261130-063012-417", plan(Op.RELOAD, false, List.of("Foo"), List.of("Foo")),
            result(Op.RELOAD, ReportFixtures.AT, timings), List.of());
    }

    @Test
    void successGolden() {
        golden("reload-ok.txt", text().plain(ReportFixtures.success()));
    }

    @Test
    void failureWithRollbackAndLeaksGolden() {
        golden("reload-failed.txt", text().plain(ReportFixtures.failed()));
    }

    @Test
    void ownTimeLeavesOutPluginCodeAndWaiting() {
        var totals = ReportFixtures.success().totals();
        assertEquals(9_300_000, totals.ownMainNanos());
        assertEquals(15_900_000, totals.pluginNanos());
        assertEquals(800_000, totals.asyncNanos());
        assertEquals(2_000_000, totals.waitNanos());
        assertEquals("9.3", ReportTotals.ms(totals.ownMainNanos()));
    }

    @Test
    void pluginCodeAboveFiftyMillisecondsIsNotOurTime() {
        var lines = text().plain(report(List.of(timing(Step.LOAD, "Foo", 4_000_000), code(Step.ENABLE, "Foo", 400_000_000))));
        assertFalse(lines.contains("50 ms를 넘었습니다"));
        assertTrue(lines.contains("PlugManX 4.0 ms, 플러그인(서버의 끄기 작업 포함) 400.0 ms"));
    }

    @Test
    void theMarkNeedsMoreThanFiftyMilliseconds() {
        var exactly = text().plain(report(List.of(timing(Step.LOAD, "Foo", 50_000_000))));
        var above = text().plain(report(List.of(timing(Step.LOAD, "Foo", 50_000_001))));
        assertFalse(exactly.contains("50 ms를 넘었습니다") || exactly.contains("50 ms를 넘음"));
        // the step has its own line, and the total has the line of the total
        assertEquals(1, above.split("50 ms를 넘었습니다", -1).length - 1);
        assertEquals(1, above.split("50 ms를 넘음", -1).length - 1);
        assertTrue(above.contains("- 불러오기 Foo: 50.0 ms, 50 ms를 넘음"), above);
    }

    @Test
    void severalStepsEachUnderTheLimitCanStillSumOverIt() {
        var plain = text().plain(report(List.of(timing(Step.LOAD, "Foo", 30_000_000), timing(Step.ENABLE, "Foo", 30_000_000))));
        assertEquals(1, plain.split("50 ms를 넘었습니다", -1).length - 1, "the total only");
        assertFalse(plain.contains("50 ms를 넘음"));
        assertTrue(plain.contains("PlugManX 60.0 ms"));
    }

    @Test
    void colourCodesInANameStayText() {
        var plan = plan(Op.RELOAD, false, List.of("A&cB"), List.of("A&cB"));
        var report = new Report("20261130-063012-417", plan, result(Op.RELOAD, ReportFixtures.AT, List.of(timing(Step.LOAD, "A&cB", 1_000_000))), List.of());
        var lines = text().lines(report);
        assertTrue(lines.stream().map(PlainTextComponentSerializer.plainText()::serialize).anyMatch(line -> line.contains("A&cB")));
    }

    @Test
    void aStepOfTheWholeOperationHasNoPluginAndNeverShowsAStar() {
        var plain = text().plain(report(List.of(timing(Step.FINISH, "*", 1_000_000),
            new StepTiming(Step.DATA, PluginId.OPERATION, 2_000_000, 3_000_000, 4_000_000, 0, 0, false),
            timing(Step.COMMANDS, "*", 60_000_000))));
        assertTrue(plain.contains("- 마무리: 1.0 ms"), plain);
        assertTrue(plain.contains("- 데이터 리로드: 2.0 ms"), plain);
        assertFalse(plain.contains("*"), plain);
        // no key has a place for the operation on these lines, so the operation takes the place of the plugin
        assertTrue(plain.contains("- 데이터 리로드 다시 불러오기: 메인 밖 3.0 ms"), plain);
        assertTrue(plain.contains("- 데이터 리로드 다시 불러오기: 기다림 4.0 ms"), plain);
        assertTrue(plain.contains("- 명령어 다시 불러오기: 60.0 ms, 50 ms를 넘음"), plain);
    }

    @Test
    void neitherFixtureEverPrintsAStar() {
        assertFalse(text().plain(ReportFixtures.success()).contains("*"));
        assertFalse(text().plain(ReportFixtures.failed()).contains("*"));
    }

    @Test
    void aFindingAndAnUnappliedFeatureNameTheirPlugin() {
        var success = text().plain(ReportFixtures.success());
        assertTrue(success.contains("- Foo 태그: --data 필요 (Foo.jar!/data/tags.json)"), success);
        var failed = text().plain(ReportFixtures.failed());
        assertTrue(failed.contains("적용 안 됨: Foo (조합법)"), failed);
        assertFalse(failed.contains("Foo.jar!/recipes"), "the evidence is not needed by that line");
    }

    @Test
    void aFileIsShownRelativeToTheServerFolderAndOutsideItByNameOnly() {
        var inside = SERVER.resolve("plugins/PlugManX/crash/Foo-1.txt");
        var outside = SERVER.getParent().resolve("elsewhere/secret/Foo-2.txt");
        var shown = new ArrayList<String>();
        for (var dump : List.of(inside, outside, Path.of("crash/Foo-3.txt"), Path.of("../up/Foo-4.txt"), SERVER.resolve("../other/Foo-5.txt"))) {
            var failure = new Failure(Step.LOAD, id("Foo"), "failed", List.of(), Optional.of(dump));
            var base = report(List.of());
            var result = base.result();
            var changed = new Result(result.op(), false, result.outcomes(), result.skipped(), false, List.of(failure), result.timings(),
                result.cleaned(), result.residues(), result.notApplied(), 0, 0, result.at());
            var plain = text().plain(new Report(base.id(), base.plan(), changed, List.of()));
            shown.add(plain.lines().filter(line -> line.startsWith("오류 기록: ")).findFirst().orElseThrow());
            assertFalse(plain.contains(SERVER.getParent().toString()), plain);
        }
        assertEquals(List.of("오류 기록: plugins/PlugManX/crash/Foo-1.txt", "오류 기록: Foo-2.txt", "오류 기록: crash/Foo-3.txt",
            "오류 기록: Foo-4.txt", "오류 기록: Foo-5.txt"), shown);
    }

    @Test
    void theFileTextEndsWithOneLineEndAndHasNoCarriageReturn() {
        var plain = text().plain(ReportFixtures.success());
        assertTrue(plain.endsWith("\n"));
        assertFalse(plain.endsWith("\n\n"));
        assertFalse(plain.contains("\r"));
    }
}
