package kr.hirest.plugman.core.report;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.StepTiming;

import java.util.Collection;
import java.util.function.Function;

/**
 * A report as JSON: {@code schema} 1, fields always in the order of this class, counts as exact nanoseconds with
 * rounded milliseconds beside them for people. Any thread. {@link #read} takes back what {@link #write} made.
 */
public final class ReportJson {
    /**
     * Version of the layout. A reader refuses a file with another number.
     */
    public static final int SCHEMA = 1;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private ReportJson() {
    }

    /**
     * Pretty printed, {@code \n} line ends, a line end after the last line.
     */
    public static String write(Report report) {
        return GSON.toJson(tree(report)) + "\n";
    }

    /**
     * @throws IllegalArgumentException not a report of this schema
     */
    public static Report read(String text) {
        return ReportJsonReader.read(text);
    }

    public static JsonObject tree(Report report) {
        var result = report.result();
        var root = new JsonObject();
        root.addProperty("schema", SCHEMA);
        root.addProperty("id", report.id());
        root.addProperty("at", result.at().toString());
        root.addProperty("op", result.op().name());
        root.addProperty("subject", report.subject());
        root.addProperty("success", result.success());
        root.addProperty("rolledBack", result.rolledBack());
        root.add("plan", plan(report.plan()));
        root.add("outcomes", array(result.outcomes().entrySet(), e -> object("plugin", e.getKey().name(), "outcome", e.getValue().name())));
        root.add("skipped", skipped(result.skipped()));
        root.add("failures", array(result.failures(), ReportJson::failure));
        root.add("notApplied", array(result.notApplied(), ReportJson::finding));
        root.add("cleaned", array(result.cleaned(), ReportJson::cleaned));
        root.add("residues", array(result.residues(), JsonPrimitive::new));
        root.addProperty("resent", result.resent());
        root.addProperty("resendSkipped", result.resendSkipped());
        root.add("timing", timing(report));
        root.add("leaks", array(report.leaks(), ReportJson::leak));
        return root;
    }

    private static JsonObject plan(Plan plan) {
        var out = new JsonObject();
        out.addProperty("op", plan.op().name());
        out.add("targets", array(plan.targets(), id -> new JsonPrimitive(id.name())));
        out.addProperty("all", plan.all());
        out.add("options", object("data", plan.options().data(), "force", plan.options().force(),
            "dependents", plan.options().dependents().name()));
        out.add("unloadOrder", array(plan.unloadOrder(), id -> new JsonPrimitive(id.name())));
        out.add("loadOrder", array(plan.loadOrder(), id -> new JsonPrimitive(id.name())));
        out.add("jars", array(plan.jars().entrySet(), e -> object("plugin", e.getKey().name(), "file", Report.slash(e.getValue()))));
        out.add("findings", array(plan.findings(), ReportJson::finding));
        out.add("skipped", skipped(plan.skipped()));
        out.add("risks", array(plan.risks(), ReportJson::reason));
        plan.refusal().ifPresent(reason -> out.add("refusal", reason(reason)));
        out.addProperty("fingerprint", plan.fingerprint());
        return out;
    }

    private static JsonObject timing(Report report) {
        var totals = report.totals();
        var out = new JsonObject();
        out.addProperty("ownMainMs", ReportTotals.tenths(totals.ownMainNanos()) / 10.0);
        out.addProperty("pluginMs", ReportTotals.tenths(totals.pluginNanos()) / 10.0);
        out.addProperty("asyncMs", ReportTotals.tenths(totals.asyncNanos()) / 10.0);
        out.addProperty("waitMs", ReportTotals.tenths(totals.waitNanos()) / 10.0);
        out.addProperty("lockMs", ReportTotals.tenths(totals.lockNanos()) / 10.0);
        out.addProperty("eventLoopMs", ReportTotals.tenths(totals.eventLoopNanos()) / 10.0);
        out.addProperty("slow", totals.slow());
        out.add("steps", array(report.result().timings(), ReportJson::step));
        return out;
    }

    private static JsonObject step(StepTiming timing) {
        return object("step", timing.step().name(), "plugin", timing.id().name(), "pluginCode", timing.pluginCode(),
            "mainNanos", timing.mainNanos(), "asyncNanos", timing.asyncNanos(), "waitNanos", timing.waitNanos(),
            "lockNanos", timing.lockNanos(), "eventLoopNanos", timing.eventLoopNanos(),
            "slow", !timing.pluginCode() && ReportTotals.slow(timing.mainNanos()));
    }

    private static JsonObject failure(Failure failure) {
        var out = object("step", failure.step().name(), "plugin", failure.id().name(), "message", failure.message(),
            "residues", array(failure.residues(), JsonPrimitive::new));
        failure.crashDump().ifPresent(dump -> out.addProperty("crashDump", Report.slash(dump)));
        return out;
    }

    private static JsonObject finding(FeatureFinding finding) {
        return object("plugin", finding.plugin().name(), "feature", finding.feature().name(), "support", finding.support().name(),
            "evidence", finding.evidence());
    }

    private static JsonObject cleaned(CleanCount count) {
        return object("what", count.what(), "count", count.count());
    }

    private static JsonArray skipped(Collection<Skip> skips) {
        return array(skips, skip -> object("plugin", skip.id().name(), "reason", reason(skip.reason())));
    }

    private static JsonObject reason(Reason reason) {
        return object("key", reason.key().path(), "args", array(reason.args(), ReportJson::argument));
    }

    /**
     * Text stays a string; a message without arguments is {@code {key}}; a nested reason is {@code {key, args}}.
     */
    private static JsonElement argument(Object argument) {
        return switch (argument) {
            case String text -> new JsonPrimitive(text);
            case MessageKey key -> object("key", key.path());
            case Reason nested -> reason(nested);
            default -> throw new IllegalArgumentException(argument.getClass().getName());
        };
    }

    private static JsonObject leak(LeakNote note) {
        return object("plugin", note.id().name(), "version", note.version(), "verdict", note.verdict().name(),
            "seconds", note.seconds(), "holders", array(note.holders(), holder ->
                object("where", holder.where(), "detail", holder.detail(), "certain", holder.certain())));
    }

    private static <T> JsonArray array(Collection<T> values, Function<T, ? extends JsonElement> convert) {
        var array = new JsonArray();
        values.forEach(value -> array.add(convert.apply(value)));
        return array;
    }

    /**
     * Pairs of a field name and a String, Boolean, Number or JsonElement.
     */
    private static JsonObject object(Object... pairs) {
        var out = new JsonObject();
        for (var i = 0; i < pairs.length; i += 2) {
            var name = (String) pairs[i];
            switch (pairs[i + 1]) {
                case String text -> out.addProperty(name, text);
                case Boolean flag -> out.addProperty(name, flag);
                case Number number -> out.addProperty(name, number);
                case JsonElement element -> out.add(name, element);
                default -> throw new IllegalArgumentException(name);
            }
        }
        return out;
    }
}
