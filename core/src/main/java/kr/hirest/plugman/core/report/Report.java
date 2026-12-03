package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.util.Copies;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * An operation as it is kept in memory and in the files: the plan, the result and, later, what became of the
 * unloaded class loaders. Immutable.
 *
 * @param id format {@code yyyyMMdd-HHmmss-SSS} in UTC, unique within a data folder
 */
public record Report(String id, Plan plan, Result result, List<LeakNote> leaks) {
    public Report {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(result, "result");
        leaks = Copies.list(leaks, "leaks");
    }

    public Report withLeaks(List<LeakNote> leaks) {
        return new Report(id, plan, result, leaks);
    }

    public String subject() {
        return subject(plan, result);
    }

    /**
     * What the operation was about: {@code all} for a whole-server run, else the first target, with {@code +n} when
     * there are n more. A plan without a target (it was refused) is named after its first member.
     */
    public static String subject(Plan plan, Result result) {
        if (plan.all()) return "all";
        if (!plan.targets().isEmpty()) {
            var more = plan.targets().size() - 1;
            return plan.targets().getFirst().name() + (more > 0 ? "+" + more : "");
        }
        if (!plan.loadOrder().isEmpty()) return plan.loadOrder().getFirst().name();
        if (!plan.unloadOrder().isEmpty()) return plan.unloadOrder().getFirst().name();
        return result.outcomes().keySet().stream().findFirst().map(PluginId::name).orElse("-");
    }

    public boolean involves(PluginId plugin) {
        return plan.targets().contains(plugin) || plan.loadOrder().contains(plugin) || plan.unloadOrder().contains(plugin)
            || result.outcomes().containsKey(plugin);
    }

    public ReportTotals totals() {
        return ReportTotals.of(result.timings());
    }

    /**
     * A path as text with {@code /}, so that files look the same on every system.
     */
    static String slash(Path path) {
        return path.toString().replace('\\', '/');
    }
}
