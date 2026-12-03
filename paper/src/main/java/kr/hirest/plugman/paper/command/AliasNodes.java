package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The commands.yml alias nodes that loads registered, by the plugin they were registered for. Part of
 * {@link CommandLedger}. They outlive a data reload, because the server moves these nodes to the new tree, and they
 * outlive their plugin when their targets do: then they belong to nobody (key null). Main thread only.
 */
final class AliasNodes {
    private final Map<PluginMeta, List<CommandNode<CommandSourceStack>>> nodes = new IdentityHashMap<>();

    void record(PluginMeta owner, CommandNode<CommandSourceStack> alias) {
        nodes.computeIfAbsent(owner, k -> new ArrayList<>()).add(alias);
    }

    List<CommandNode<CommandSourceStack>> of(PluginMeta owner) {
        return List.copyOf(nodes.getOrDefault(owner, List.of()));
    }

    void forget(PluginMeta owner) {
        nodes.remove(owner);
    }

    /** Every recorded alias node, whichever plugin it was for. */
    List<CommandNode<CommandSourceStack>> all() {
        var out = new ArrayList<CommandNode<CommandSourceStack>>();
        for (var list : nodes.values()) out.addAll(list);
        return out;
    }

    /** The alias node left the tree. */
    void forget(CommandNode<?> alias) {
        for (var list : nodes.values()) list.removeIf(node -> node == alias);
        nodes.values().removeIf(List::isEmpty);
    }

    /** The plugin is unloaded: the aliases that outlive it, because their targets are still there, belong to nobody. */
    void orphan(PluginMeta owner) {
        var left = nodes.remove(owner);
        if (left != null && !left.isEmpty()) nodes.computeIfAbsent(null, k -> new ArrayList<>()).addAll(left);
    }
}
