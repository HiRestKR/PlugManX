package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.leak.LeakEntry;
import kr.hirest.plugman.core.leak.Verdict;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.Holder;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static kr.hirest.plugman.core.report.ReportFixtures.result;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ReportSubjectTest {
    private static Plan plan(boolean all, List<String> targets, List<String> unload, List<String> load, Optional<Reason> refusal) {
        return new Plan(Op.RELOAD, targets.stream().map(ReportFixtures::id).toList(), all, new OpOptions(false, false, DependentsMode.LINKED),
            unload.stream().map(ReportFixtures::id).toList(), load.stream().map(ReportFixtures::id).toList(), Map.of(), List.of(), List.of(),
            List.of(), refusal, "fp");
    }

    private static String subject(Plan plan) {
        return Report.subject(plan, result(Op.RELOAD, ReportFixtures.AT, List.of()));
    }

    @Test
    void theFirstTargetWithHowManyMoreThereAre() {
        assertEquals("Foo", subject(plan(false, List.of("Foo"), List.of("Bar", "Foo"), List.of("Foo", "Bar"), Optional.empty())));
        assertEquals("Foo+2", subject(plan(false, List.of("Foo", "Bar", "Baz"), List.of(), List.of(), Optional.empty())));
    }

    @Test
    void allIsAll() {
        assertEquals("all", subject(plan(true, List.of(), List.of("B", "A"), List.of("A", "B"), Optional.empty())));
    }

    @Test
    void aRefusedPlanWithoutATargetIsNamedAfterItsFirstMember() {
        var refusal = Optional.of(Reason.of(MessageKey.REFUSED_NOT_FOUND, "Nobody"));
        assertEquals("A", subject(plan(false, List.of(), List.of("B", "A"), List.of("A", "B"), refusal)));
        assertEquals("B", subject(plan(false, List.of(), List.of("B", "A"), List.of(), refusal)));
        var nothing = new Result(Op.RELOAD, false, Map.of(), List.of(), false, List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0, ReportFixtures.AT);
        assertEquals("Foo", subject(plan(false, List.of(), List.of(), List.of(), refusal)), "then the first outcome");
        assertEquals("-", Report.subject(plan(false, List.of(), List.of(), List.of(), refusal), nothing));
    }

    @Test
    void severalTargetsGiveAFileNameWithPlusAndTheReportIsFoundForEveryTarget() {
        var report = new Report("x", plan(false, List.of("Foo", "Bar"), List.of(), List.of("Bar", "Foo"), Optional.empty()),
            result(Op.RELOAD, ReportFixtures.AT, List.of()), List.of());
        assertEquals("Foo+1", report.subject());
        assertEquals("Foo+1", ReportFiles.safe(report.subject()));
        assertEquals(true, report.involves(id("bar")));
        assertEquals(false, report.involves(id("Baz")));
    }

    @Test
    void leakEntriesBecomeNotes() {
        var holders = List.of(new Holder("thread", "pool-1", true));
        var entries = List.of(
            new LeakEntry(id("Foo"), "1.0", Instant.EPOCH, Verdict.COLLECTED, Duration.ofSeconds(12), List.of(), true, Optional.empty(), false),
            new LeakEntry(id("Bar"), "2.0", Instant.EPOCH, Verdict.WAITING, Duration.ofMillis(30_900), holders, false, Optional.empty(), true),
            new LeakEntry(id("Baz"), "3.0", Instant.EPOCH, Verdict.SUSPECT, Duration.ofMinutes(10), holders, true, Optional.of("IllegalStateException"), true));
        assertEquals(List.of(
            new LeakNote(id("Foo"), "1.0", LeakNote.Verdict.COLLECTED, 12, List.of()),
            new LeakNote(id("Bar"), "2.0", LeakNote.Verdict.WAITING, 30, holders),
            new LeakNote(id("Baz"), "3.0", LeakNote.Verdict.SUSPECT, 600, holders)), LeakNotes.of(entries));
        assertEquals(List.of(), LeakNotes.of(List.of()));
    }
}
