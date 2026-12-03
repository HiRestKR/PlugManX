package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.engine.TargetRef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * What the steps of one {@link Cleaner#run} hand over: counts (each under a {@code clean.*} key) and residues (each a
 * catalogue reason). Not thread safe; a run belongs to one thread.
 */
public final class CleanRun {
    private final TargetRef target;
    private final Map<MessageKey, Integer> counts = new LinkedHashMap<>();
    private final List<Reason> residues = new ArrayList<>();

    CleanRun(TargetRef target) {
        this.target = Objects.requireNonNull(target, "target");
    }

    public TargetRef target() {
        return target;
    }

    /** Adds {@code n} to the count under {@code key}, a {@code CLEAN_*} key; zero and negative numbers are ignored. */
    public void count(MessageKey key, int n) {
        Counts.what(key);
        if (n > 0) counts.merge(key, n, Integer::sum);
    }

    /** Something that could not be cleaned; {@code key} is a {@code RESIDUE_*} key. */
    public void residue(MessageKey key, Object... args) {
        residues.add(Reason.of(key, args));
    }

    List<CleanCount> counts() {
        var out = new ArrayList<CleanCount>();
        counts.forEach((key, n) -> out.add(new CleanCount(Counts.what(key), n)));
        return out;
    }

    List<String> residues(Function<Reason, String> text) {
        var out = new ArrayList<String>();
        for (var reason : residues) {
            var line = text.apply(reason);
            if (!out.contains(line)) out.add(line);
        }
        return out;
    }
}
