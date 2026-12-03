package kr.hirest.plugman.core.report;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Holder;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Reads what {@link ReportJson#write} made. The derived fields (totals, subject, slow marks) are ignored.
 */
final class ReportJsonReader {
    /**
     * How many reasons may sit inside one another; Messages shows four, so more is not a report of ours.
     */
    static final int MAX_DEPTH = 8;

    private ReportJsonReader() {
    }

    static Report read(String text) {
        try {
            var root = JsonParser.parseString(text).getAsJsonObject();
            if (root.get("schema").getAsInt() != ReportJson.SCHEMA)
                throw new IllegalArgumentException("report schema " + root.get("schema"));
            var plan = plan(root.getAsJsonObject("plan"));
            var outcomes = new LinkedHashMap<PluginId, Outcome>();
            for (var entry : objects(root, "outcomes"))
                outcomes.put(id(entry, "plugin"), Outcome.valueOf(string(entry, "outcome")));
            var steps = objects(root.getAsJsonObject("timing"), "steps").stream().map(ReportJsonReader::step).toList();
            var result = new Result(Op.valueOf(string(root, "op")), root.get("success").getAsBoolean(), outcomes,
                list(root, "skipped", ReportJsonReader::skip), root.get("rolledBack").getAsBoolean(),
                list(root, "failures", ReportJsonReader::failure), steps, list(root, "cleaned", ReportJsonReader::cleaned),
                strings(root, "residues"), list(root, "notApplied", ReportJsonReader::finding),
                root.get("resent").getAsInt(), root.get("resendSkipped").getAsInt(), Instant.parse(string(root, "at")));
            return new Report(string(root, "id"), plan, result, list(root, "leaks", ReportJsonReader::leak));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not a PlugManX report: " + e, e);
        }
    }

    private static Plan plan(JsonObject plan) {
        var options = plan.getAsJsonObject("options");
        var jars = new LinkedHashMap<PluginId, Path>();
        for (var entry : objects(plan, "jars")) jars.put(id(entry, "plugin"), Path.of(string(entry, "file")));
        var refusal = plan.has("refusal") ? Optional.of(reason(plan.getAsJsonObject("refusal"), 0)) : Optional.<Reason>empty();
        return new Plan(Op.valueOf(string(plan, "op")), ids(plan, "targets"), plan.get("all").getAsBoolean(),
            new OpOptions(options.get("data").getAsBoolean(), options.get("force").getAsBoolean(),
                DependentsMode.valueOf(string(options, "dependents"))),
            ids(plan, "unloadOrder"), ids(plan, "loadOrder"), jars, list(plan, "findings", ReportJsonReader::finding),
            list(plan, "skipped", ReportJsonReader::skip), list(plan, "risks", object -> reason(object, 0)), refusal,
            string(plan, "fingerprint"));
    }

    private static StepTiming step(JsonObject step) {
        return new StepTiming(Step.valueOf(string(step, "step")), id(step, "plugin"), step.get("mainNanos").getAsLong(),
            step.get("asyncNanos").getAsLong(), step.get("waitNanos").getAsLong(), step.get("lockNanos").getAsLong(),
            step.get("eventLoopNanos").getAsLong(), step.get("pluginCode").getAsBoolean());
    }

    private static Failure failure(JsonObject failure) {
        var dump = failure.has("crashDump") ? Optional.of(Path.of(string(failure, "crashDump"))) : Optional.<Path>empty();
        return new Failure(Step.valueOf(string(failure, "step")), id(failure, "plugin"), string(failure, "message"),
            strings(failure, "residues"), dump);
    }

    private static FeatureFinding finding(JsonObject finding) {
        return new FeatureFinding(id(finding, "plugin"), Feature.valueOf(string(finding, "feature")),
            Support.valueOf(string(finding, "support")), string(finding, "evidence"));
    }

    private static CleanCount cleaned(JsonObject count) {
        return new CleanCount(string(count, "what"), count.get("count").getAsInt());
    }

    private static Skip skip(JsonObject skip) {
        return new Skip(id(skip, "plugin"), reason(skip.getAsJsonObject("reason"), 0));
    }

    private static Reason reason(JsonObject reason, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("reasons nested deeper than " + MAX_DEPTH);
        var arguments = new ArrayList<Object>();
        reason.getAsJsonArray("args").forEach(element -> arguments.add(argument(element, depth)));
        return new Reason(key(reason), arguments);
    }

    /**
     * A string is text, an object with {@code args} a nested reason, any other object a message without arguments.
     */
    private static Object argument(JsonElement element, int depth) {
        if (element.isJsonObject()) {
            var object = element.getAsJsonObject();
            return object.has("args") ? reason(object, depth + 1) : key(object);
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) return element.getAsString();
        throw new IllegalArgumentException("message argument " + element);
    }

    private static MessageKey key(JsonObject object) {
        var path = string(object, "key");
        return MessageKey.byPath(path).orElseThrow(() -> new IllegalArgumentException("unknown message " + path));
    }

    private static LeakNote leak(JsonObject note) {
        return new LeakNote(id(note, "plugin"), string(note, "version"), LeakNote.Verdict.valueOf(string(note, "verdict")),
            note.get("seconds").getAsLong(), list(note, "holders", holder ->
            new Holder(string(holder, "where"), string(holder, "detail"), holder.get("certain").getAsBoolean())));
    }

    private static String string(JsonObject object, String name) {
        return object.get(name).getAsString();
    }

    private static PluginId id(JsonObject object, String name) {
        return new PluginId(string(object, name));
    }

    private static List<String> strings(JsonObject object, String name) {
        var out = new ArrayList<String>();
        object.getAsJsonArray(name).forEach(element -> out.add(element.getAsString()));
        return out;
    }

    private static List<PluginId> ids(JsonObject object, String name) {
        return strings(object, name).stream().map(PluginId::new).toList();
    }

    private static List<JsonObject> objects(JsonObject object, String name) {
        var out = new ArrayList<JsonObject>();
        object.getAsJsonArray(name).forEach(element -> out.add(element.getAsJsonObject()));
        return out;
    }

    private static <T> List<T> list(JsonObject object, String name, Function<JsonObject, T> read) {
        return objects(object, name).stream().map(read).toList();
    }
}
