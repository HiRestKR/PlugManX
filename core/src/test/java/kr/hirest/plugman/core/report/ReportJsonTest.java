package kr.hirest.plugman.core.report;

import com.google.gson.JsonParser;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static kr.hirest.plugman.core.report.ReportFixtures.golden;
import static kr.hirest.plugman.core.report.ReportFixtures.id;
import static kr.hirest.plugman.core.report.ReportFixtures.plan;
import static kr.hirest.plugman.core.report.ReportFixtures.result;
import static kr.hirest.plugman.core.report.ReportFixtures.timing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportJsonTest {
    @Test
    void successGolden() {
        golden("reload-ok.json", ReportJson.write(ReportFixtures.success()));
    }

    @Test
    void failureWithRollbackAndLeaksGolden() {
        golden("reload-failed.json", ReportJson.write(ReportFixtures.failed()));
    }

    @Test
    void schemaIsOneAndTheFieldsComeInAFixedOrder() {
        var root = JsonParser.parseString(ReportJson.write(ReportFixtures.failed())).getAsJsonObject();
        assertEquals(1, root.get("schema").getAsInt());
        assertEquals(List.of("schema", "id", "at", "op", "subject", "success", "rolledBack", "plan", "outcomes", "skipped",
            "failures", "notApplied", "cleaned", "residues", "resent", "resendSkipped", "timing", "leaks"),
            List.copyOf(root.keySet()));
        assertEquals(List.of("ownMainMs", "pluginMs", "asyncMs", "waitMs", "lockMs", "eventLoopMs", "slow", "steps"),
            List.copyOf(root.getAsJsonObject("timing").keySet()));
    }

    @Test
    void sameReportGivesSameBytes() {
        assertEquals(ReportJson.write(ReportFixtures.success()), ReportJson.write(ReportFixtures.success()));
    }

    @Test
    void whatIsWrittenCanBeReadBack() {
        for (var report : List.of(ReportFixtures.success(), ReportFixtures.failed())) {
            assertEquals(report, ReportJson.read(ReportJson.write(report)));
        }
    }

    @Test
    void slowMarksAreInTheFile() {
        var root = JsonParser.parseString(ReportJson.write(ReportFixtures.failed())).getAsJsonObject();
        assertTrue(root.getAsJsonObject("timing").get("slow").getAsBoolean());
        var steps = root.getAsJsonObject("timing").getAsJsonArray("steps");
        assertFalse(steps.get(0).getAsJsonObject().get("slow").getAsBoolean());
        assertTrue(steps.get(1).getAsJsonObject().get("slow").getAsBoolean());
    }

    @Test
    void unicodeQuotesAndMarkupSurvive() {
        var name = "한글 \"플러그인\" <b>&";
        var report = new Report("20261130-063012-417", plan(Op.RELOAD, false, List.of(name), List.of(name)),
            result(Op.RELOAD, ReportFixtures.AT, List.of(timing(Step.LOAD, name, 1_000_000))), List.of());
        var text = ReportJson.write(report);
        assertTrue(text.contains("<b>&"), "html escaping is off");
        assertEquals(report, ReportJson.read(text));
    }

    @Test
    void timesAreExactNanosAndRoundedMillis() {
        var report = new Report("20261130-063012-417", plan(Op.RELOAD, false, List.of("Foo"), List.of("Foo")),
            result(Op.RELOAD, ReportFixtures.AT, List.of(timing(Step.LOAD, "Foo", 12_345_678))), List.of());
        var timing = JsonParser.parseString(ReportJson.write(report)).getAsJsonObject().getAsJsonObject("timing");
        assertEquals(12.3, timing.get("ownMainMs").getAsDouble());
        assertEquals(12_345_678L, timing.getAsJsonArray("steps").get(0).getAsJsonObject().get("mainNanos").getAsLong());
    }

    @Test
    void textMessagesAndNestedReasonsAsArgumentsComeBackAsTheyWere() {
        var nested = Reason.of(MessageKey.SKIP_REFUSED, Reason.of(MessageKey.REFUSED_NOT_FOUND, "Foo"));
        var withKey = Reason.of(MessageKey.RISK_NO_ROLLBACK, "Foo", MessageKey.REASON_NOT_CAPTURED);
        var base = ReportFixtures.success();
        var plan = base.plan();
        var changed = new Plan(plan.op(), plan.targets(), plan.all(), plan.options(), plan.unloadOrder(), plan.loadOrder(), plan.jars(),
            plan.findings(), List.of(new Skip(id("Baz"), nested)), List.of(withKey, nested), Optional.of(nested), plan.fingerprint());
        var report = new Report(base.id(), changed, base.result(), List.of());
        var text = ReportJson.write(report);
        assertEquals(report, ReportJson.read(text));
        var risk = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("plan").getAsJsonArray("risks")
            .get(0).getAsJsonObject().getAsJsonArray("args");
        assertEquals("Foo", risk.get(0).getAsString());
        assertEquals("reason.not-captured", risk.get(1).getAsJsonObject().get("key").getAsString());
        assertFalse(risk.get(1).getAsJsonObject().has("args"), "a message without arguments is not a reason");
    }

    @Test
    void anythingElseIsRefused() {
        var good = ReportJson.write(ReportFixtures.success());
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read(good.replace("\"schema\": 1", "\"schema\": 2")));
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read("not json"));
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read("[]"));
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read("{}"));
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read(good.replace("risk.same-jar", "risk.no-such-key")));
        assertThrows(IllegalArgumentException.class, () -> ReportJson.read(good.replace("\"DONE\"", "\"MAYBE\"")));
    }
}
