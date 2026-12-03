package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Puts plugins behind what they need. Plugins that need each other form a block; inside a block the weaker edges are left
 * out and the rest decides, level by level: all edges, then the declared ones, then the required ones. So a required edge is
 * broken only by a cycle of required edges, where server order is left. Pure, any thread.
 */
final class NeedsOrder {
    private final List<Map<PluginId, Set<PluginId>>> levels;
    private final Comparator<PluginId> byIndex;

    /**
     * @param levels  who needs whom, the most edges first; each level has an entry for every plugin
     * @param byIndex server order
     */
    NeedsOrder(List<Map<PluginId, Set<PluginId>>> levels, Comparator<PluginId> byIndex) {
        this.levels = levels;
        this.byIndex = byIndex;
    }

    /**
     * @param nodes in server order
     */
    List<PluginId> run(List<PluginId> nodes) {
        return List.copyOf(run(nodes, 0));
    }

    private List<PluginId> run(List<PluginId> nodes, int level) {
        if (nodes.size() < 2 || level == levels.size()) return nodes;
        var needs = levels.get(level);
        var blocks = new StrongComponents(nodes, needs, byIndex).run();
        var blockOf = new HashMap<PluginId, Integer>();
        for (var i = 0; i < blocks.size(); i++) for (var id : blocks.get(i)) blockOf.put(id, i);
        var after = new ArrayList<Set<Integer>>();
        var waiting = new int[blocks.size()];
        for (var i = 0; i < blocks.size(); i++) after.add(new HashSet<>());
        for (var user : nodes) {
            for (var needed : needs.get(user)) {
                if (!blockOf.containsKey(needed)) continue;
                int from = blockOf.get(needed), to = blockOf.get(user);
                if (from != to && after.get(from).add(to)) waiting[to]++;
            }
        }
        var ready = new PriorityQueue<Integer>();
        for (var i = 0; i < waiting.length; i++) if (waiting[i] == 0) ready.add(i);
        var ordered = new ArrayList<PluginId>(nodes.size());
        while (!ready.isEmpty()) {
            var block = ready.poll();
            ordered.addAll(run(blocks.get(block), level + 1));
            for (var next : after.get(block)) if (--waiting[next] == 0) ready.add(next);
        }
        return ordered;
    }
}
