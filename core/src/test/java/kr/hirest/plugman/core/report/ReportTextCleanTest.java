package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.testkit.VirtualClock;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A text that comes from a plugin or a server cannot add a line of its own to a report.
 */
class ReportTextCleanTest {
    private static final String BAD = "one\ntwo\r\nthree\u0085four five six\u0007seven\ttab";

    @TempDir
    Path folder;

    private ReportText text() {
        return new ReportText(new Messages(folder, new VirtualClock(), reason -> {
        }), ReportFixtures.ZONE, Path.of("server").toAbsolutePath());
    }

    private static Report hostile() {
        var base = ReportFixtures.failed();
        var plan = base.plan();
        var nested = Reason.of(MessageKey.SKIP_REFUSED, Reason.of(MessageKey.REFUSED_NOT_FOUND, BAD));
        var changed = new Plan(plan.op(), plan.targets(), plan.all(), plan.options(), plan.unloadOrder(), plan.loadOrder(), plan.jars(),
            List.of(new FeatureFinding(id("Fo\no"), Feature.TAGS, Support.NEEDS_DATA, BAD)), plan.skipped(),
            List.of(Reason.of(MessageKey.RISK_SAME_JAR, BAD), nested), Optional.of(nested), plan.fingerprint());
        var result = base.result();
        var failure = new Failure(Step.LOAD, id("Fo\no"), BAD, List.of(BAD), Optional.empty());
        var changedResult = new Result(result.op(), false, result.outcomes(), result.skipped(), result.rolledBack(), List.of(failure),
            result.timings(), result.cleaned(), List.of(BAD), result.notApplied(), result.resent(), result.resendSkipped(), result.at());
        var leaks = List.of(new LeakNote(id("Bar\n"), "1\n0", LeakNote.Verdict.WAITING, 30, List.of(new Holder(BAD, BAD, true))));
        return new Report(base.id(), changed, changedResult, leaks);
    }

    @Test
    void noArgumentTextCanBreakALineOrAddOne() {
        var report = hostile();
        var serializer = PlainTextComponentSerializer.plainText();
        var lines = text().lines(report).stream().map(serializer::serialize).toList();
        for (var line : lines) {
            assertFalse(line.chars().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029), "a line break in " + line);
        }
        var plain = text().plain(report);
        assertEquals(lines.size() + 1, plain.split("\n", -1).length, "the file has the lines of the chat and no more");
        assertTrue(plain.contains("one two  three four five six seven tab"), plain);
        assertTrue(plain.contains("Fo o"), "a plugin name too");
    }
}
