package kr.hirest.plugman.paper.leak;

import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.PluginIdentifiableCommand;

/**
 * Root command nodes, and the nodes they redirect to, whose command, requirement, redirect modifier, Bukkit command or
 * suggestions were defined by the old plugin, or whose Bukkit command belongs to it. Children below the root are not
 * walked: that keeps 5,000 roots in budget.
 */
final class CommandChecks {
    private static final int MAX_REDIRECTS = 8;

    /** Which part of a command belongs to the old plugin: its kind and the class or plugin name. */
    record Part(HolderText kind, String name) {
    }

    private CommandChecks() {
    }

    static void nodes(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var root : view.commandRoots()) {
            if (scan.over(round++)) return;
            CommandNode<?> node = root;
            for (var hops = 0; node != null && hops <= MAX_REDIRECTS; hops++) {
                var part = owned.ownsObject(node) ? new Part(HolderText.KIND_COMMAND, Names.of(node)) : Trust.server(node.getClass()) ? ownedPart(node, owned) : null;
                if (part != null) {
                    if (hops == 0) scan.add(HolderText.COMMAND, root.getName(), part.kind(), part.name());
                    else scan.add(HolderText.COMMAND_REDIRECT, root.getName(), node.getName(), part.kind(), part.name());
                    break;
                }
                if (!Trust.server(node.getClass())) break;
                var next = node.getRedirect();
                node = next == node ? null : next;
            }
        }
    }

    /**
     * What of a Bukkit command belongs to the old plugin. A command from plugin.yml is a {@code PluginCommand}, a class of
     * the server, so its owner, executor and tab completer are asked as well as its own class.
     */
    static Part bukkitPart(Command command, LoaderSet owned) {
        if (command == null) return null;
        if (owned.ownsObject(command)) return new Part(HolderText.KIND_BUKKIT_COMMAND, Names.of(command));
        if (!Trust.server(command.getClass())) return null;
        if (command instanceof PluginIdentifiableCommand identified && owned.ownsObject(identified.getPlugin())) {
            return new Part(HolderText.KIND_BUKKIT_PLUGIN, Names.plugin(identified.getPlugin(), owned));
        }
        if (command instanceof PluginCommand plugin) {
            if (owned.ownsObject(plugin.getExecutor())) return new Part(HolderText.KIND_BUKKIT_EXECUTOR, Names.of(plugin.getExecutor()));
            if (owned.ownsObject(plugin.getTabCompleter())) return new Part(HolderText.KIND_BUKKIT_COMPLETER, Names.of(plugin.getTabCompleter()));
        }
        return null;
    }

    private static Part ownedPart(CommandNode<?> node, LoaderSet owned) {
        if (owned.ownsObject(node.getCommand())) return new Part(HolderText.KIND_COMMAND, Names.of(node.getCommand()));
        if (owned.ownsObject(node.getRequirement())) return new Part(HolderText.KIND_REQUIREMENT, Names.of(node.getRequirement()));
        if (owned.ownsObject(node.getRedirectModifier())) return new Part(HolderText.KIND_MODIFIER, Names.of(node.getRedirectModifier()));
        if (node instanceof BukkitCommandNode bukkit) {
            var part = bukkitPart(bukkit.getBukkitCommand(), owned);
            if (part != null) return part;
        }
        if (node instanceof ArgumentCommandNode<?, ?> argument && owned.ownsObject(argument.getCustomSuggestions())) {
            return new Part(HolderText.KIND_SUGGESTIONS, Names.of(argument.getCustomSuggestions()));
        }
        return null;
    }
}
