package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Function;

/**
 * Facts that readers of a plan need. Any thread.
 */
public final class PlanText {
    /**
     * More members than this need {@code confirm}.
     */
    public static final int CONFIRM_ABOVE = 10;

    private PlanText() {
    }

    /**
     * The plugins the plan touches: the ones to unload, then the ones to load that are not among them.
     */
    public static List<PluginId> members(Plan plan) {
        var members = new LinkedHashSet<>(plan.unloadOrder());
        members.addAll(plan.loadOrder());
        return List.copyOf(members);
    }

    /**
     * Reload and restart of all plugins count as a whole; everything else, also enable and disable of all, by its largest
     * bundle.
     *
     * @param split cuts an {@code all} plan into its bundles
     */
    public static boolean needsConfirm(Plan plan, Function<Plan, List<Plan>> split) {
        if (members(plan).size() <= CONFIRM_ABOVE) return false;
        if (!plan.all() || plan.op() == Op.RELOAD || plan.op() == Op.RESTART) return true;
        return split.apply(plan).stream().anyMatch(bundle -> members(bundle).size() > CONFIRM_ABOVE);
    }
}
