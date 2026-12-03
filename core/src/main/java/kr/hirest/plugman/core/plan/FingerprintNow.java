package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginId;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Measures a plan again: the plan and where the chosen jars lie now. Main thread.
 */
@FunctionalInterface
public interface FingerprintNow extends BiFunction<Plan, Map<PluginId, Path>, String> {
    /**
     * Who used {@code id} when the plan was made: required, declared or linked. Empty when that is not known.
     */
    default Set<PluginId> users(Plan plan, PluginId id) {
        return Set.of();
    }

    /**
     * Measures several plans in the same tick, from one listing of the plugins where the implementation can.
     *
     * @return in the same order; null for a plan that could not be measured
     */
    default List<String> all(List<Plan> plans, Map<PluginId, Path> jars) {
        var out = new ArrayList<String>();
        for (var plan : plans) {
            try {
                out.add(apply(plan, jars));
            } catch (RuntimeException | LinkageError e) {
                out.add(null);
            }
        }
        return out;
    }
}
