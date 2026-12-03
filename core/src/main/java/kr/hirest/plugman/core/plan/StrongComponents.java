package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strongly connected blocks (Tarjan) of the graph that some nodes induce, where {@code needs} says who needs whom. The
 * blocks, and the members of each block, come in snapshot order. Pure; the depth of the recursion is the number of plugins.
 */
final class StrongComponents {
    private final List<PluginId> nodes;
    private final Map<PluginId, Set<PluginId>> needs;
    private final Comparator<PluginId> byIndex;
    private final Set<PluginId> inside;
    private final Map<PluginId, Integer> number = new HashMap<>();
    private final Map<PluginId, Integer> low = new HashMap<>();
    private final Deque<PluginId> stack = new ArrayDeque<>();
    private final Set<PluginId> onStack = new HashSet<>();
    private final List<List<PluginId>> blocks = new ArrayList<>();

    /**
     * @param nodes   the members, already in snapshot order
     * @param byIndex snapshot order
     */
    StrongComponents(List<PluginId> nodes, Map<PluginId, Set<PluginId>> needs, Comparator<PluginId> byIndex) {
        this.nodes = nodes;
        this.needs = needs;
        this.byIndex = byIndex;
        inside = new HashSet<>(nodes);
    }

    List<List<PluginId>> run() {
        for (var node : nodes) if (!number.containsKey(node)) visit(node);
        blocks.sort((a, b) -> byIndex.compare(a.get(0), b.get(0)));
        return blocks;
    }

    private void visit(PluginId node) {
        number.put(node, number.size());
        low.put(node, number.get(node));
        stack.push(node);
        onStack.add(node);
        for (var next : needs.get(node)) {
            if (!inside.contains(next)) continue;
            if (!number.containsKey(next)) {
                visit(next);
                low.put(node, Math.min(low.get(node), low.get(next)));
            } else if (onStack.contains(next)) {
                low.put(node, Math.min(low.get(node), number.get(next)));
            }
        }
        if (!low.get(node).equals(number.get(node))) return;
        var block = new ArrayList<PluginId>();
        PluginId member;
        do {
            member = stack.pop();
            onStack.remove(member);
            block.add(member);
        } while (!member.equals(node));
        block.sort(byIndex);
        blocks.add(List.copyOf(block));
    }
}
