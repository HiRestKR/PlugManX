package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The nodes that the current operation itself put into the tree, by identity: nodes a load placed, nodes an unload
 * restored on a plain label, and nodes an unload rebuilt in place of a node of the unloaded plugin that had to stay for
 * the children of others. Also the nodes that stay and from which an unload took the plugin's command: a reload puts
 * its command there again, as it was. Part of {@link CommandLedger}; forgotten when the operation ends. Main thread only.
 */
final class OperationNodes {
    /** {@code node} stands under {@code parent} where a node of {@code plugin} stood; it has none of the plugin's code. */
    record Rebuilt(String plugin, CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> node) {
    }

    /**
     * A root of {@code plugin} at {@code label} was removed; {@code children} (and {@code command}, when not null) are
     * of other plugins and stay below that label.
     */
    record Graft(String plugin, String label, Object command, List<CommandNode<CommandSourceStack>> children) {
    }

    /** A root node that {@code plugin} put over {@code covered} (or null) in the first phase of its load. */
    private record Begun(String plugin, CommandNode<CommandSourceStack> covered) {
    }

    private final Map<CommandNode<?>, Begun> begun = new IdentityHashMap<>();
    private final Set<CommandNode<?>> dead = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Graft> grafts = new ArrayList<>();
    private final Set<CommandNode<?>> placed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<CommandNode<?>> restored = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<Rebuilt> rebuilt = new ArrayList<>();
    private final Map<CommandNode<?>, String> uncommanded = new IdentityHashMap<>();

    void clear() {
        placed.clear();
        restored.clear();
        rebuilt.clear();
        uncommanded.clear();
        grafts.clear();
        begun.clear();
        dead.clear();
    }

    void begun(String plugin, CommandNode<CommandSourceStack> node, CommandNode<CommandSourceStack> covered) {
        begun.put(node, new Begun(plugin, covered));
    }

    /** The load of {@code plugin} was undone: what it had put into the tree in its first phase must never come back. */
    void died(String plugin) {
        begun.forEach((node, entry) -> {
            if (entry.plugin().equalsIgnoreCase(plugin)) dead.add(node);
        });
    }

    boolean isDead(CommandNode<?> node) {
        return dead.contains(node);
    }

    /** What a node of a first phase was put over, or null. */
    CommandNode<CommandSourceStack> covered(CommandNode<?> node) {
        var entry = begun.get(node);
        return entry == null ? null : entry.covered();
    }

    void markPlaced(CommandNode<?> node) {
        placed.add(node);
    }

    void markRestored(CommandNode<?> node) {
        placed.add(node);
        restored.add(node);
    }

    boolean isPlaced(CommandNode<?> node) {
        return placed.contains(node);
    }

    boolean isRestored(CommandNode<?> node) {
        return restored.contains(node);
    }

    /** Records the foreign part of a removed root; an earlier record for the same label of the plugin is replaced. */
    void graft(Graft graft) {
        grafts.removeIf(g -> g.plugin().equalsIgnoreCase(graft.plugin()) && g.label().equals(graft.label()));
        grafts.add(graft);
    }

    List<Graft> graftsOf(String plugin) {
        var out = new ArrayList<Graft>();
        for (var g : grafts) if (g.plugin().equalsIgnoreCase(plugin)) out.add(g);
        return out;
    }

    /** An unload took the command of {@code plugin} off a node that stays. */
    void uncommanded(String plugin, CommandNode<?> node) {
        uncommanded.put(node, plugin.toLowerCase(java.util.Locale.ROOT));
    }

    boolean wasUncommanded(String plugin, CommandNode<?> node) {
        return plugin.toLowerCase(java.util.Locale.ROOT).equals(uncommanded.get(node));
    }

    /** Records a rebuilt node; an earlier one at the same place is replaced. */
    void rebuilt(String plugin, CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> node) {
        rebuilt.removeIf(r -> r.parent() == parent && r.node().getName().equals(node.getName()));
        rebuilt.add(new Rebuilt(plugin, parent, node));
    }

    List<Rebuilt> rebuiltOf(String plugin) {
        var out = new ArrayList<Rebuilt>();
        for (var r : rebuilt) if (r.plugin().equalsIgnoreCase(plugin)) out.add(r);
        return out;
    }

    boolean isRebuilt(CommandNode<?> node) {
        for (var r : rebuilt) if (r.node() == node) return true;
        return false;
    }
}
