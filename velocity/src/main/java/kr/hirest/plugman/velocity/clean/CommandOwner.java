package kr.hirest.plugman.velocity.clean;

import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import kr.hirest.plugman.velocity.internals.CapturedValues;
import kr.hirest.plugman.velocity.internals.CommandHandles;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Decides who owns a registered command. A meta that names a plugin decides by that plugin. A meta without one has no
 * wrapper in the proxy, so the owner is the first plugin class found in the command, a requirement or a suggestion
 * provider of the root node: the target's own class makes it the target's, a class of another plugin makes it that plugin's
 * even if the target's objects hang below it. For a command that the proxy wrapped in its own lambda (simple and raw
 * commands) the values that lambda captured are looked at one level deep, by class loader only. When the root has no plugin
 * class of its own, the children decide; children of two different plugins, or a lambda whose captured values cannot be
 * read, make the owner {@link Ownership#UNKNOWN}: nothing is removed and the cleaner reports it. A plugin object is never
 * walked into and none of its methods is called. Engine thread; reads only. Not final so that a test can widen the gap
 * between the check and the removal.
 */
public class CommandOwner {
    /** Whose command it is: the target's, somebody else's, or not decidable. */
    public enum Ownership {
        TARGET, OTHER, UNKNOWN
    }

    /** What one object or one node says: a plugin class of the target, of another plugin, nothing, or cannot be told. */
    private enum Verdict {
        TARGET, FOREIGN, NONE, UNKNOWN
    }

    private static final int DEPTH = 8;
    private static final int REGISTRANT_DEPTH = 32;

    private final CommandHandles commands;
    private final PluginHandles plugins;
    private final Function<Object, Optional<List<Object>>> captured;

    public CommandOwner(VelocityInternals internals) {
        this(internals, CapturedValues::read);
    }

    /** @param captured reads the values a proxy lambda captured; a test passes one that fails */
    CommandOwner(VelocityInternals internals, Function<Object, Optional<List<Object>>> captured) {
        commands = internals.commands();
        plugins = internals.plugins();
        this.captured = captured;
    }

    /**
     * @param node the root child of the alias, or null when there is none
     */
    public Ownership ownership(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
        var plugin = meta.getPlugin();
        if (plugin != null) return target.holds(plugin) ? Ownership.TARGET : Ownership.OTHER;
        return ownershipOfNode(target, node);
    }

    public final boolean owns(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
        return ownership(target, meta, node) == Ownership.TARGET;
    }

    /** Whose command tree {@code node} is. */
    public Ownership ownershipOfNode(CleanTarget target, CommandNode<CommandSource> node) {
        return switch (verdict(target, node, 0)) {
            case TARGET -> Ownership.TARGET;
            case UNKNOWN -> Ownership.UNKNOWN;
            case FOREIGN, NONE -> Ownership.OTHER;
        };
    }

    /**
     * Whether a root node, registered under a meta that names the target, positively belongs to another plugin. The proxy wraps
     * every command of a tree that is registered under a plugin (children included), so the tree shows who registered it: a
     * wrapper that names the target means the target's; wrappers of other plugins only, or a command that is not wrapped at all
     * (another plugin registered the alias without a plugin in its meta), mean another plugin's. A tree without any command
     * (a redirect root, a root with subcommands that have none) is the target's whatever its requirements say: the meta
     * decides, and a requirement of a library plugin proves nothing. A redirect is not followed: its destination is a node of
     * its own. No node at all counts as foreign: only the meta is left.
     */
    boolean provenForeign(CleanTarget target, CommandNode<CommandSource> node) {
        if (node == null) return true;
        var registrants = new ArrayList<Object>();
        var unwrapped = new int[1];
        collectRegistrants(node, Collections.newSetFromMap(new IdentityHashMap<>()), registrants, unwrapped, 0);
        return (!registrants.isEmpty() || unwrapped[0] > 0) && registrants.stream().noneMatch(target::holds);
    }

    private void collectRegistrants(CommandNode<CommandSource> node, Set<Object> visited, List<Object> registrants, int[] unwrapped, int depth) {
        if (node == null || depth > REGISTRANT_DEPTH || !visited.add(node)) return;
        var command = node.getCommand();
        if (command != null) {
            var registrant = commands.isWrapper(command) ? commands.registrant(command) : null;
            if (registrant != null) registrants.add(registrant);
            else unwrapped[0]++;
        }
        for (var child : node.getChildren()) collectRegistrants(child, visited, registrants, unwrapped, depth + 1);
    }

    /**
     * Whether a root of another plugin (its own command or requirement comes first) has an object of the target below it. Such a
     * root stays, but it holds the target's loader, so the cleaner reports it.
     */
    boolean foreignHoldingTarget(CleanTarget target, CommandNode<CommandSource> node) {
        if (node == null || own(target, node) != Verdict.FOREIGN) return false;
        for (var child : node.getChildren()) {
            if (verdict(target, child, 1) == Verdict.TARGET) return true;
        }
        return false;
    }

    public final boolean ownsNode(CleanTarget target, CommandNode<CommandSource> node) {
        return ownershipOfNode(target, node) == Ownership.TARGET;
    }

    private Verdict verdict(CleanTarget target, CommandNode<CommandSource> node, int depth) {
        if (node == null || depth > DEPTH) return Verdict.NONE;
        var own = own(target, node);
        if (own == Verdict.FOREIGN) return Verdict.FOREIGN;
        var below = new boolean[Verdict.values().length];
        for (var child : node.getChildren()) below[verdict(target, child, depth + 1).ordinal()] = true;
        var targets = below[Verdict.TARGET.ordinal()];
        var foreign = below[Verdict.FOREIGN.ordinal()];
        var unknown = below[Verdict.UNKNOWN.ordinal()];
        if (own == Verdict.TARGET) return foreign || unknown ? Verdict.UNKNOWN : Verdict.TARGET;
        if (own == Verdict.UNKNOWN || unknown || (targets && foreign)) return Verdict.UNKNOWN;
        if (targets) return Verdict.TARGET;
        return foreign ? Verdict.FOREIGN : Verdict.NONE;
    }

    /** What the node's own command, requirements and suggestion provider say; the first plugin class decides. */
    private Verdict own(CleanTarget target, CommandNode<CommandSource> node) {
        var unknown = false;
        var command = node.getCommand();
        Object[] sources;
        if (command != null && commands.isWrapper(command)) {
            var registrant = commands.registrant(command);
            if (registrant != null) return target.holds(registrant) ? Verdict.TARGET : Verdict.FOREIGN;
            sources = new Object[] {commands.delegate(command)};
        } else {
            sources = new Object[] {command};
        }
        var rest = new Object[] {node.getRequirement(), node.getContextRequirement(),
            node instanceof ArgumentCommandNode<?, ?> argument ? argument.getCustomSuggestions() : null};
        for (var group : List.of(sources, rest)) {
            for (var callable : group) {
                var verdict = callable(target, callable);
                if (verdict == Verdict.TARGET || verdict == Verdict.FOREIGN) return verdict;
                unknown |= verdict == Verdict.UNKNOWN;
            }
        }
        return unknown ? Verdict.UNKNOWN : Verdict.NONE;
    }

    /** A command, requirement or provider: a class of the target, of another plugin, or a lambda of the proxy that captured one. */
    private Verdict callable(CleanTarget target, Object callable) {
        if (callable == null) return Verdict.NONE;
        if (target.owns(callable)) return Verdict.TARGET;
        if (ofAPlugin(callable)) return Verdict.FOREIGN;
        if (!callable.getClass().isHidden()) return Verdict.NONE;
        var values = captured.apply(callable);
        if (values.isEmpty()) return Verdict.UNKNOWN;
        for (var value : values.get()) {
            if (target.owns(value)) return Verdict.TARGET;
            if (value != null && ofAPlugin(value)) return Verdict.FOREIGN;
        }
        return Verdict.NONE;
    }

    /** Whether the class of {@code object} comes from a plugin class loader or from one below it. */
    private boolean ofAPlugin(Object object) {
        for (var loader = object.getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (plugins.isPluginLoader(loader)) return true;
        }
        return false;
    }
}
