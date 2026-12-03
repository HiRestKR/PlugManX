package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How an operation ended.
 */
public record Result(Op op, boolean success, Map<PluginId, Outcome> outcomes, List<Skip> skipped, boolean rolledBack,
                     List<Failure> failures, List<StepTiming> timings, List<CleanCount> cleaned,
                     List<String> residues, List<FeatureFinding> notApplied, int resent, int resendSkipped,
                     Instant at) {
    public Result {
        Objects.requireNonNull(op, "op");
        outcomes = Copies.map(outcomes, "outcomes");
        skipped = Copies.list(skipped, "skipped");
        failures = Copies.list(failures, "failures");
        timings = Copies.list(timings, "timings");
        cleaned = Copies.list(cleaned, "cleaned");
        residues = Copies.list(residues, "residues");
        notApplied = Copies.list(notApplied, "notApplied");
        Objects.requireNonNull(at, "at");
    }
}
