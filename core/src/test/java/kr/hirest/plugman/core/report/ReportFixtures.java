package kr.hirest.plugman.core.report;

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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Operations as the reports see them. Paths are synthetic and relative; the zone is fixed, so goldens are stable.
 */
final class ReportFixtures {
    static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    /**
     * 15:30:12.417 in {@link #ZONE}, so the id, which is in UTC, is 20261130-063012-417.
     */
    static final Instant AT = Instant.parse("2026-11-30T06:30:12.417Z");

    private ReportFixtures() {
    }

    static PluginId id(String name) {
        return new PluginId(name);
    }

    static StepTiming timing(Step step, String plugin, long main) {
        return new StepTiming(step, id(plugin), main, 0, 0, 0, 0, false);
    }

    static StepTiming code(Step step, String plugin, long main) {
        return new StepTiming(step, id(plugin), main, 0, 0, 0, 0, true);
    }

    static Plan plan(Op op, boolean all, List<String> unload, List<String> load) {
        var jars = new LinkedHashMap<PluginId, Path>();
        var index = 0;
        for (var name : load) jars.put(id(name), Path.of("plugins/p" + index++ + ".jar"));
        var targets = all ? List.<PluginId>of() : List.of(id((load.isEmpty() ? unload : load).getFirst()));
        return new Plan(op, targets, all, new OpOptions(false, false, DependentsMode.LINKED), unload.stream().map(ReportFixtures::id).toList(),
            load.stream().map(ReportFixtures::id).toList(), jars, List.of(), List.of(), List.of(), Optional.empty(), "fp-" + op);
    }

    static Result result(Op op, Instant at, List<StepTiming> timings) {
        return new Result(op, true, Map.of(id("Foo"), Outcome.DONE), List.of(), false, List.of(), timings, List.of(), List.of(),
            List.of(), 0, 0, at);
    }

    /**
     * A reload of Foo and Bar that worked: every optional part of the text is there.
     */
    static Report success() {
        var plan = new Plan(Op.RELOAD, List.of(id("Foo")), false, new OpOptions(false, false, DependentsMode.LINKED),
            List.of(id("Bar"), id("Foo")), List.of(id("Foo"), id("Bar")),
            new LinkedHashMap<>(Map.of(id("Foo"), Path.of("plugins/Foo.jar"))),
            List.of(new FeatureFinding(id("Foo"), Feature.TAGS, Support.NEEDS_DATA, "Foo.jar!/data/tags.json")),
            List.of(), List.of(new Reason(MessageKey.RISK_SAME_JAR, List.of("Foo"))), Optional.empty(), "abc123");
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(id("Foo"), Outcome.DONE);
        outcomes.put(id("Bar"), Outcome.DONE);
        var timings = List.of(
            timing(Step.DISABLE, "Bar", 1_200_000), code(Step.DISABLE, "Bar", 3_400_000),
            new StepTiming(Step.CLEAN, id("Foo"), 2_300_000, 800_000, 0, 0, 0, false),
            timing(Step.LOAD, "Foo", 4_100_000), code(Step.ENABLE, "Foo", 12_500_000),
            timing(Step.COMMANDS, "*", 1_000_000),
            new StepTiming(Step.FINISH, PluginId.OPERATION, 700_000, 0, 2_000_000, 0, 0, false));
        var result = new Result(Op.RELOAD, true, outcomes, List.of(new Skip(id("Baz"), new Reason(MessageKey.SKIP_PROTECTED, List.of()))),
            false, List.of(), timings, List.of(new CleanCount("commands", 3), new CleanCount("listeners", 12)), List.of(),
            List.of(), 12, 1, AT);
        return new Report("20261130-063012-417", plan, result, List.of());
    }

    /**
     * A reload of Foo that failed while loading and went back to the old file; one step is slow, there are residues,
     * a crash dump and leak notes.
     */
    static Report failed() {
        var plan = plan(Op.RELOAD, false, List.of("Foo"), List.of("Foo"));
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        outcomes.put(id("Foo"), Outcome.RESTORED);
        var failure = new Failure(Step.LOAD, id("Foo"), "NoSuchMethodError: \"x\" <init>", List.of("task 12 still runs"),
            Optional.of(Path.of("crash/Foo-1.txt")));
        var timings = List.of(timing(Step.DISABLE, "Foo", 3_000_000), timing(Step.LOAD, "Foo", 55_000_000),
            timing(Step.ROLLBACK, "Foo", 4_500_000));
        var result = new Result(Op.RELOAD, false, outcomes, List.of(), true, List.of(failure), timings,
            List.of(new CleanCount("tasks", 2)), List.of("class loader of Foo still open"),
            List.of(new FeatureFinding(id("Foo"), Feature.RECIPES, Support.WORKS, "Foo.jar!/recipes")), 0, 0, AT);
        var leaks = List.of(
            new LeakNote(id("Foo"), "1.0", LeakNote.Verdict.COLLECTED, 12, List.of()),
            new LeakNote(id("Bar"), "2.1", LeakNote.Verdict.WAITING, 30, List.of(new Holder("thread pool-3", "Bar-worker", true))),
            new LeakNote(id("Baz"), "0.9", LeakNote.Verdict.SUSPECT, 600, List.of(new Holder("static field", "Api.INSTANCE", false))));
        return new Report("20261130-063012-418", plan, result, leaks);
    }

    /**
     * Compares with {@code report-golden/<name>}. A different text is written to {@code build/golden-actual/<name>}.
     */
    static void golden(String name, String actual) {
        try (var in = ReportFixtures.class.getResourceAsStream("/report-golden/" + name)) {
            var expected = in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
            if (actual.equals(expected)) return;
            var out = Path.of("build", "golden-actual", name);
            Files.createDirectories(out.getParent());
            Files.writeString(out, actual, StandardCharsets.UTF_8);
            if (expected == null) fail("no golden " + name + ", the text is in " + out);
            assertEquals(expected, actual, "golden " + name + ", the text is in " + out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
