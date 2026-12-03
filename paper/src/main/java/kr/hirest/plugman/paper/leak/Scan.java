package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * What one cheap probe has found so far, and its clock. Holds holders (strings) only. One call, one thread.
 */
final class Scan {
    static final int MAX_HOLDERS = 100;
    private static final int CHECK_EVERY = 32;

    private final LongSupplier nanos;
    private final long start;
    private final long budget;
    private final List<Holder> found = new ArrayList<>();
    private final Set<HolderText> partial = new LinkedHashSet<>();
    private HolderText group = HolderText.GROUP_THREADS;
    private boolean expired;
    private boolean truncated;

    Scan(LongSupplier nanos, long budgetNanos) {
        this.nanos = nanos;
        this.start = nanos.getAsLong();
        this.budget = budgetNanos;
    }

    void enter(HolderText name) {
        group = name;
    }

    /** True once the budget is used up. Reads the clock. */
    boolean expired() {
        if (!expired && nanos.getAsLong() - start >= budget) expired = true;
        return expired;
    }

    /**
     * For loops: true when the group must stop, checking the clock only on every 32nd round. The group is then listed
     * as partly checked.
     */
    boolean over(int round) {
        if (round % CHECK_EVERY != 0 && !expired) return false;
        if (!expired()) return false;
        partial.add(group);
        return true;
    }

    /** A certain holder. */
    void add(HolderText text, Object... args) {
        if (found.size() >= MAX_HOLDERS) {
            truncated = true;
            return;
        }
        found.add(text.holder(true, args));
    }

    void notChecked(HolderText failedGroup, String exceptionClass) {
        found.add(HolderText.NOT_CHECKED_FAILED.holder(false, failedGroup.text(), exceptionClass));
    }

    /** The groups that did not run, plus the ones that stopped half way, as one holder. */
    void notChecked(List<HolderText> skipped) {
        var all = new LinkedHashSet<>(partial);
        all.addAll(skipped);
        if (all.isEmpty()) return;
        var names = new ArrayList<String>();
        for (var name : all) names.add(name.text());
        found.add(HolderText.NOT_CHECKED_TIME.holder(false, String.join(", ", names)));
    }

    List<Holder> result() {
        if (truncated) found.add(HolderText.MORE_HOLDERS.holder(false));
        return List.copyOf(found);
    }
}
