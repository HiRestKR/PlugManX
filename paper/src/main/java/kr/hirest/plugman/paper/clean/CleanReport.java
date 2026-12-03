package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Result of a {@link Cleaner}: counts by kind (the {@code what} of the catalogue), the steps that threw, and the
 * residues as finished text.
 */
public record CleanReport(List<CleanCount> counts, List<StepFailure> failures, List<String> residues) {
    public CleanReport {
        counts = List.copyOf(counts);
        failures = List.copyOf(failures);
        residues = List.copyOf(residues);
    }

    public static CleanReport empty() {
        return new CleanReport(List.of(), List.of(), List.of());
    }

    /** True when any step threw: the result is "cleaned with errors". */
    public boolean withErrors() {
        return !failures.isEmpty();
    }

    /** True when a step with the fatal flag threw. */
    public boolean fatal() {
        return failures.stream().anyMatch(StepFailure::fatal);
    }

    /** Both reports in one: counts of the same kind added, failures joined, equal residue lines once. */
    public CleanReport plus(CleanReport other) {
        var merged = new LinkedHashMap<String, Integer>();
        for (var list : List.of(counts, other.counts)) for (var count : list) merged.merge(count.what(), count.count(), Integer::sum);
        var sums = new ArrayList<CleanCount>();
        merged.forEach((what, n) -> sums.add(new CleanCount(what, n)));
        var failed = new ArrayList<>(failures);
        failed.addAll(other.failures);
        var lines = new ArrayList<>(residues);
        for (var line : other.residues) if (!lines.contains(line)) lines.add(line);
        return new CleanReport(sums, failed, lines);
    }
}
