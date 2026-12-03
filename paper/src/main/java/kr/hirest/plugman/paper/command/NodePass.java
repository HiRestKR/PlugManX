package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static kr.hirest.plugman.paper.command.NodeOwner.Info;
import static kr.hirest.plugman.paper.command.NodeOwner.Kind;
import static kr.hirest.plugman.paper.command.NodeOwner.Relation;

/**
 * One classification session of {@link NodeOwner} for one target: the loader table, the plugin tables and the subtree
 * summaries are made once and reused for every node. Brigadier nodes compare and hash by content, which walks their
 * subtree, so nothing here keys a map by a node except identity maps. Main thread only.
 */
public final class NodePass {
    /** What a subtree holds, the node included: whether it has commands, whether all are the target's, whether any code is, whether any node redirects. */
    record Summary(boolean anyExec, boolean allExecOwned, boolean anyOwned, boolean anyRedirect) {
        /** A tree has thousands of nodes and only these. */
        private static final Summary[] ALL = new Summary[16];

        static {
            for (var i = 0; i < ALL.length; i++) ALL[i] = new Summary((i & 1) != 0, (i & 2) != 0, (i & 4) != 0, (i & 8) != 0);
        }

        static Summary of(boolean anyExec, boolean allExecOwned, boolean anyOwned, boolean anyRedirect) {
            return ALL[(anyExec ? 1 : 0) | (allExecOwned ? 2 : 0) | (anyOwned ? 4 : 0) | (anyRedirect ? 8 : 0)];
        }

        /** An executable node that the target did not define. */
        boolean foreignExec() {
            return anyExec && !allExecOwned;
        }
    }

    /** A node and what it was classified as. */
    static final class Classified {
        final CommandNode<CommandSourceStack> node;
        Info info;

        Classified(CommandNode<CommandSourceStack> node, Info info) {
            this.node = node;
            this.info = info;
        }
    }

    private static final String MINECRAFT = "minecraft:";

    private final CommandSurface surface;
    private final CommandTarget target;
    private final NodeIdentity identity;
    private final Map<CommandNode<?>, Summary> summaries = new IdentityHashMap<>();
    private final Map<String, Throwable> broken = new LinkedHashMap<>();
    private final Set<CommandNode<?>> targetNodes = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<CommandNode<?>> following = Collections.newSetFromMap(new IdentityHashMap<>());

    NodePass(CommandSurface surface, CommandTarget target) {
        this.surface = surface;
        this.target = target;
        this.identity = new NodeIdentity(surface, target, broken::putIfAbsent);
    }

    public CommandTarget target() {
        return target;
    }

    /** The loaded plugin whose loader, library loader included, defined the class of the code object, or null. */
    public Plugin pluginOwning(Object code) {
        return identity.pluginOwning(code);
    }

    public Info classify(CommandNode<CommandSourceStack> node) {
        var info = identity(node);
        return info != null ? info : raw(node);
    }

    /**
     * Classifies every node, then lets code-less redirects that lead into a node removed as the target's follow it,
     * until nothing changes. A list, not a map: see the class comment.
     */
    @SuppressWarnings("unchecked")
    public List<Classified> classifyAll(Collection<CommandNode<CommandSourceStack>> roots) {
        var out = new ArrayList<Classified>(roots.size());
        for (var root : roots) {
            var info = guarded(root);
            out.add(new Classified(root, info));
            if (info.target()) targetNodes.add(root);
        }
        Set<CommandNode<?>> below = null;
        boolean changed = true;
        while (changed) {
            changed = false;
            for (var entry : out) {
                if (entry.node.getRedirect() == null || entry.info.target() || entry.info.owner() != null || broken.containsKey(entry.node.getName())) continue;
                try {
                    if (!codeless(entry.node) || identity(entry.node) != null) continue;
                    var redirect = entry.node.getRedirect();
                    if (!targetNodes.contains(redirect) && !created(redirect)) {
                        if (below == null) below = belowTargets();
                        if (!below.contains(redirect) || summary(redirect).foreignExec()) continue;
                    }
                } catch (RuntimeException | LinkageError e) {
                    broken.putIfAbsent(entry.node.getName(), e);
                    continue;
                }
                entry.info = new Info(Kind.RAW, Relation.TARGET, null, null, null);
                targetNodes.add(entry.node);
                changed = true;
            }
        }
        return out;
    }

    /** A node that cannot be looked at is left alone and remembered. */
    private Info guarded(CommandNode<CommandSourceStack> root) {
        try {
            return classify(root);
        } catch (RuntimeException | LinkageError e) {
            broken.putIfAbsent(root.getName(), e);
            return new Info(Kind.VANILLA, Relation.NONE, null, null, null);
        }
    }

    /** The nodes that could not be looked at or asked whose they are, by label, with the cause. */
    Map<String, Throwable> broken() {
        return broken;
    }

    /** Every node below a root that is removed as the target's: they leave the tree with it. */
    @SuppressWarnings("unchecked")
    private Set<CommandNode<?>> belowTargets() {
        var seen = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
        var queue = new ArrayDeque<CommandNode<CommandSourceStack>>();
        for (var node : targetNodes) queue.addAll(childrenOf((CommandNode<CommandSourceStack>) node));
        while (!queue.isEmpty()) {
            var next = queue.poll();
            if (seen.add(next)) queue.addAll(childrenOf(next));
        }
        return seen;
    }

    /** The children, none of a node that throws. */
    private Collection<CommandNode<CommandSourceStack>> childrenOf(CommandNode<CommandSourceStack> node) {
        try {
            return node.getChildren();
        } catch (RuntimeException | LinkageError e) {
            broken.putIfAbsent(node.getName(), e);
            return List.of();
        }
    }

    /** What the subtree of the node, the node included, holds. */
    Summary summary(CommandNode<CommandSourceStack> node) {
        var children = node.getChildren();
        // a node without children is asked as fast as it is looked up, and half of a tree are such
        var childless = children.isEmpty();
        if (!childless) {
            var known = summaries.get(node);
            if (known != null) return known;
        }
        var command = node.getCommand();
        boolean anyExec = command != null;
        boolean allOwned = !anyExec || owned(command);
        boolean anyOwned = anyExec && allOwned || ownCodeBesideCommand(node);
        boolean anyRedirect = node.getRedirect() != null;
        if (childless) return Summary.of(anyExec, allOwned, anyOwned, anyRedirect);
        for (var child : children) {
            var below = summary(child);
            anyExec |= below.anyExec();
            allOwned &= below.allExecOwned();
            anyOwned |= below.anyOwned();
            anyRedirect |= below.anyRedirect();
        }
        var made = Summary.of(anyExec, allOwned, anyOwned, anyRedirect);
        summaries.put(node, made);
        return made;
    }

    private boolean ownCodeBesideCommand(CommandNode<?> node) {
        var requirement = node.getRequirement();
        return !NodeOwner.defaultRequirement(requirement) && owned(requirement) || owned(node.getRedirectModifier())
            || node instanceof ArgumentCommandNode<?, ?> argument && (owned(argument.getCustomSuggestions()) || owned(argument.getType()));
    }

    /** The other loaded plugin that defined the command, requirement or redirect modifier of this very node, or null. */
    public Plugin rootOwner(CommandNode<CommandSourceStack> node) {
        for (var code : new Object[]{node.getCommand(), node.getRequirement(), node.getRedirectModifier()}) {
            if (code == null || target.classOwned(code)) continue;
            var plugin = pluginOwning(code);
            if (plugin != null && !target.owns(plugin)) return plugin;
        }
        return null;
    }

    /** The first other loaded plugin that defined a command somewhere below the node, or null. Walks lazily. */
    Plugin belowOwner(CommandNode<CommandSourceStack> node) {
        var seen = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
        var queue = new ArrayDeque<CommandNode<CommandSourceStack>>(node.getChildren());
        while (!queue.isEmpty()) {
            var next = queue.poll();
            if (!seen.add(next)) continue;
            var code = next.getCommand();
            if (code != null && !target.classOwned(code)) {
                var plugin = pluginOwning(code);
                if (plugin != null && !target.owns(plugin)) return plugin;
            }
            queue.addAll(next.getChildren());
        }
        return null;
    }

    /** True when a loader of another loaded plugin defined the class of the code. */
    boolean foreign(Object code) {
        if (code == null || target.classOwned(code)) return false;
        var plugin = pluginOwning(code);
        return plugin != null && !target.owns(plugin);
    }

    /** True when the target's loaders defined the class of the code. */
    boolean owned(Object code) {
        return code != null && target.classOwned(code);
    }

    /**
     * True when only the target can have made the node: its requirement, redirect modifier, argument type or
     * suggestions are the target's. A merge never writes these, it writes the command and adds children.
     */
    boolean created(CommandNode<?> node) {
        if (owned(node.getRequirement()) || owned(node.getRedirectModifier())) return true;
        return node instanceof ArgumentCommandNode<?, ?> argument
            && (owned(argument.getCustomSuggestions()) || owned(argument.getType()));
    }

    /** True when the node or something below it runs a command that another loaded plugin defined. */
    boolean holdsForeignCommand(CommandNode<CommandSourceStack> node) {
        return foreign(node.getCommand()) || belowOwner(node) != null;
    }

    /** A node that runs nothing itself and has no code of another plugin: a requirement of the server does not count. */
    boolean codeless(CommandNode<CommandSourceStack> node) {
        return node.getCommand() == null && !foreign(node.getRequirement()) && !foreign(node.getRedirectModifier());
    }

    /**
     * A root that the server made: its {@code minecraft:} twin was copied from it and shares its requirement object.
     * Every {@code minecraft:} root counts, because nothing else can tell it from a plugin's node once its plain label
     * was replaced.
     */
    boolean vanillaRoot(CommandNode<CommandSourceStack> node) {
        var name = node.getName();
        if (name.startsWith(MINECRAFT)) return true;
        var twin = surface.root().getChild(MINECRAFT + name);
        return twin != null && twin != node && twin.getRequirement() == node.getRequirement();
    }

    /**
     * Whether the node redirects into a node that goes with the target: a root that is removed as the target's, or a
     * node that only the target can have made, wherever it is (also one that the target itself replaced since and that
     * is in no tree any more). A node that the target only merged something into does not count: it stays.
     */
    boolean redirectsIntoTarget(CommandNode<CommandSourceStack> node) {
        var redirect = node.getRedirect();
        if (redirect == null) return false;
        if (targetNodes.contains(redirect) || created(redirect)) return true;
        if (surface.root().getChild(redirect.getName()) != redirect || !following.add(node)) return false;
        try {
            return classify(redirect).target();
        } finally {
            following.remove(node);
        }
    }

    /** The classification by who made the node, or null when the node says nothing; see {@link NodeIdentity}. */
    Info identity(CommandNode<CommandSourceStack> node) {
        return identity.of(node);
    }

    /** Whether {@link #identity} says that the node is the target's. */
    boolean named(CommandNode<CommandSourceStack> node) {
        return identity.target(node);
    }

    /**
     * The loaded plugin that the node itself names: through its Bukkit command, its API meta, or the loader of its own
     * code. Never looks below the node, so it is cheap; null for a node of the server, of the target or of nobody.
     */
    Plugin ownerByCode(CommandNode<CommandSourceStack> node) {
        var info = identity.of(node);
        return info != null ? info.owner() : rootOwner(node);
    }

    private Info raw(CommandNode<CommandSourceStack> node) {
        boolean anyExecBelow = false;
        boolean anyOwnedBelow = false;
        boolean allBelowOwned = true;
        for (var child : node.getChildren()) {
            var below = summary(child);
            anyExecBelow |= below.anyExec();
            anyOwnedBelow |= below.anyOwned();
            allBelowOwned &= below.allExecOwned();
        }
        var command = node.getCommand();
        var rootOwner = rootOwner(node);
        boolean foreignBelow = anyExecBelow && !allBelowOwned;
        // only the target can have made it: it goes, and what others merged below it is kept under the label by the cleaner
        if (created(node)) return new Info(Kind.RAW, Relation.TARGET, null, null, null);
        // a requirement of the server's own classes says nothing: only code of another plugin or a vanilla twin makes the root foreign
        if (owned(command)) {
            boolean foreign = foreignBelow || rootOwner != null || vanillaRoot(node);
            return new Info(Kind.RAW, foreign ? Relation.MIXED : Relation.TARGET, rootOwner, null, null);
        }
        if (command == null && anyExecBelow && allBelowOwned && rootOwner == null && node.getRedirect() == null && !vanillaRoot(node)) {
            return new Info(Kind.RAW, Relation.TARGET, null, null, null);
        }
        if (anyOwnedBelow) return new Info(rootOwner == null ? Kind.VANILLA : Kind.RAW, Relation.MIXED, rootOwner, null, null);
        if (rootOwner == null && codeless(node) && redirectsIntoTarget(node)) return new Info(Kind.RAW, Relation.TARGET, null, null, null);
        return rootOwner == null
            ? new Info(Kind.VANILLA, Relation.NONE, null, null, null)
            : new Info(Kind.RAW, Relation.OTHER, rootOwner, null, null);
    }
}
