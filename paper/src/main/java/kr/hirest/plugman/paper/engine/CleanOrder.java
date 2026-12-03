package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.clean.CleanStep;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The order of the cleaning steps as data (design section 2). What must hold: the plugin's own close handlers run and its
 * event classes are collected before the disable; hidden entities are captured before a new instance can exist; commands
 * go while the name of the plugin can still be looked up; providers, list and tree follow; PlugManX forgets its ledgers
 * only after the steps that read them; the loaders are closed last.
 */
final class CleanOrder {
    static final List<String> BEFORE = List.of("ui", "event-classes", "permission-objects");
    static final List<String> AFTER = List.of("residual-disable", "hidden-entities-capture", "tasks", "commands", "permissions", "recipes",
        "metadata", "callbacks", "map-renderers", "mob-goals", "handler-lists", "channel-initializers", "serialization", "translators",
        "log-handlers", "gentle-unloads", "providers", "plugin-list", "dependency-tree", "block-reload-flag", "ledger", "loaders");
    private static final String LIST = "plugin-list";

    private CleanOrder() {
    }

    /** The names of the steps after the disable: a disable keeps the entry in the plugin list. */
    static List<String> after(CleanSteps.Mode mode) {
        return !mode.keepsEntry() ? AFTER : AFTER.stream().filter(name -> !name.equals(LIST)).toList();
    }

    /**
     * @throws IllegalStateException when a step is missing, unknown or there twice; nothing was run then
     */
    static List<CleanStep> sort(List<String> order, List<? extends CleanStep> steps) {
        var byName = new HashMap<String, CleanStep>();
        for (var step : steps) if (byName.put(step.name(), step) != null) throw new IllegalStateException("two steps " + step.name());
        var out = new ArrayList<CleanStep>();
        for (var name : order) {
            var step = byName.remove(name);
            if (step == null) throw new IllegalStateException("no step " + name);
            out.add(step);
        }
        if (!byName.isEmpty()) throw new IllegalStateException("steps without a place " + byName.keySet());
        return List.copyOf(out);
    }
}
