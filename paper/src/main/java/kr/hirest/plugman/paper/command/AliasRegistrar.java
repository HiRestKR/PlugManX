package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.FormattedCommandAlias;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Registers the commands.yml aliases whose target commands a load made available. The server registers every alias
 * after all plugins and gives it absolute priority, so the alias takes its label from the new plugin itself and from a
 * vanilla or server command, and never from another loaded plugin or from an alias that is already there. A label with
 * a space is skipped, as the server does. The alias nodes are recorded: a failed load removes the ones it registered,
 * and an unload removes every recorded alias one of whose targets is gone afterwards, because without that command the
 * server would not have registered it either. An alias whose targets are all still there stays. Main thread only.
 */
final class AliasRegistrar {
    private static final NodeOwner.Info ALIAS = new NodeOwner.Info(NodeOwner.Kind.ALIAS, NodeOwner.Relation.NONE, null, null, null);

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final NodeOwner owner;

    AliasRegistrar(CommandSurface surface, CommandLedger ledger, NodeOwner owner) {
        this.surface = surface;
        this.ledger = ledger;
        this.owner = owner;
    }

    /**
     * @param touched      the labels the load added or replaced
     * @param priorAliases the labels of aliases that went with the plugin's unload in this operation: a copy that the
     *                     operation placed there since is no obstacle
     * @return the alias labels that were registered
     */
    List<String> register(CommandTarget target, Set<String> touched, CommandMarks marks, Set<String> priorAliases) {
        var registered = new ArrayList<String>();
        var root = surface.root();
        var pass = owner.pass(target);
        for (var entry : new LinkedHashMap<>(surface.commandAliases()).entrySet()) {
            var key = entry.getKey().toLowerCase(Locale.ROOT);
            var commands = entry.getValue();
            if (key.contains(" ") || commands.length == 0) continue;
            var current = root.getChild(key);
            boolean copy = current != null && ledger.isPlaced(current) && priorAliases.contains(key);
            var info = current == null ? null : pass.classify(current);
            if (current != null && !copy && !takeable(info, key, marks)) continue;
            if (!targetsArrived(commands, touched)) continue;
            if (current != null) root.removeCommand(key);
            surface.knownCommands().put(key, new FormattedCommandAlias(key, commands));
            var node = root.getChild(key);
            ledger.aliasNodes().record(target.meta(), node);
            // a copy is no original: what the label gets when the alias leaves is decided then
            if (current != null && !info.target() && !ledger.isPlaced(current)) {
                ledger.record(new CommandLedger.Displacement(target.meta(), key, node, current, null, surface.dispatcher()));
            }
            registered.add(key);
        }
        return registered;
    }

    private boolean takeable(NodeOwner.Info info, String key, CommandMarks marks) {
        if (info.kind() == NodeOwner.Kind.ALIAS) return false;
        if (info.target()) return true;
        return info.kind() == NodeOwner.Kind.INTERNAL
            || (info.relation() == NodeOwner.Relation.NONE && marks.node("minecraft:" + key) != null);
    }

    /** Every command line of the alias starts with a command that exists, and one of them is new. */
    private boolean targetsArrived(String[] commands, Set<String> touched) {
        boolean fresh = false;
        for (var command : commands) {
            var first = command.split(" ")[0].toLowerCase(Locale.ROOT);
            if (surface.root().getChild(first) == null) return false;
            fresh |= touched.contains(first);
        }
        return fresh;
    }

    /** Takes out the aliases that this load of the plugin registered and that are still in the tree. */
    List<CommandCleaner.Removed> remove(CommandTarget target, Set<CommandNode<?>> gone) {
        var out = new ArrayList<CommandCleaner.Removed>();
        for (var node : ledger.aliasNodes().of(target.meta())) {
            if (surface.root().getChild(node.getName()) == node) out.add(take(node, gone));
        }
        ledger.aliasNodes().forget(target.meta());
        return out;
    }

    /**
     * Takes out the recorded aliases that have lost a target: an alias that was registered for the plugin being
     * unloaded when any target is missing, an alias of another load only when this unload took the target ({@code taken}
     * are the labels it removed; null: whatever took it, as after a data reload, which drops every command that was put
     * into the dispatcher directly) and the label is still empty after the restore. An alias that is not in the tree any
     * more is forgotten. Call again after labels were restored: an alias may be the target of another one.
     */
    List<CommandCleaner.Removed> removeDead(CommandTarget target, Set<CommandNode<?>> gone, Set<String> taken) {
        var own = ledger.aliasNodes().of(target.meta());
        var out = new ArrayList<CommandCleaner.Removed>();
        var root = surface.root();
        for (var node : ledger.aliasNodes().all()) {
            if (root.getChild(node.getName()) != node) {
                ledger.aliasNodes().forget(node);
            } else if (targetMissing(node, taken, own.stream().anyMatch(alias -> alias == node))) {
                out.add(take(node, gone));
                ledger.aliasNodes().forget(node);
            }
        }
        return out;
    }

    private boolean targetMissing(CommandNode<CommandSourceStack> node, Set<String> taken, boolean own) {
        String[] lines = null;
        for (var entry : surface.commandAliases().entrySet()) {
            if (entry.getKey().toLowerCase(Locale.ROOT).equals(node.getName())) lines = entry.getValue();
        }
        // an alias that commands.yml does not list any more cannot be judged: it stays
        if (lines == null) return false;
        for (var line : lines) {
            var first = line.split(" ")[0].toLowerCase(Locale.ROOT);
            if ((own || taken == null || taken.contains(first)) && surface.root().getChild(first) == null) return true;
        }
        return false;
    }

    private CommandCleaner.Removed take(CommandNode<CommandSourceStack> node, Set<CommandNode<?>> gone) {
        surface.root().removeCommand(node.getName());
        gone.add(node);
        return new CommandCleaner.Removed(node.getName(), node, ALIAS);
    }
}
