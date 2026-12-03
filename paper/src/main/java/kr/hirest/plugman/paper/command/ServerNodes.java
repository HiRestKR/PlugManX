package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;

/**
 * Tells the nodes of the server itself, which a loaded plugin overrides as it would at server start (contract rule
 * 11), from nodes of plugins and of unknown owners, which it never takes. Always judged by what a node was before the
 * load, as the marks have it, never by what the load made of it. Main thread only.
 */
final class ServerNodes {
    private static final String MINECRAFT = "minecraft:";

    private ServerNodes() {
    }

    /** Vanilla commands have a {@code minecraft:} twin; server internals are API or Bukkit nodes without a plugin. */
    static boolean owns(NodeOwner.Info info, String label, CommandMarks marks) {
        return info.kind() == NodeOwner.Kind.INTERNAL
            || (info.relation() == NodeOwner.Relation.NONE && marks.node(MINECRAFT + label) != null);
    }

    /**
     * True for a root node of the server that nobody had touched: a server internal, or a vanilla root that still ran
     * the command of its twin ({@code before}). The command that a merge wrote onto such a node stays.
     */
    static boolean untouchedRoot(CommandNode<?> node, Object before, CommandMarks marks, NodePass pass) {
        var name = node.getName();
        var marked = marks.node(name);
        if (marked != node) return false;
        var identity = pass.identity(marked);
        if (identity != null) return identity.kind() == NodeOwner.Kind.INTERNAL;
        if ((before != null && pass.pluginOwning(before) != null) || pass.rootOwner(marked) != null) return false;
        var twin = marks.node(name.startsWith(MINECRAFT) ? name.substring(MINECRAFT.length()) : MINECRAFT + name);
        return twin != null && twin != marked && twin.getRequirement() == marked.getRequirement() && twin.getCommand() == before;
    }
}
