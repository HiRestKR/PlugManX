package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.APICommandMeta;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.command.FormattedCommandAlias;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static kr.hirest.plugman.paper.command.NodeOwner.Info;
import static kr.hirest.plugman.paper.command.NodeOwner.Kind;
import static kr.hirest.plugman.paper.command.NodeOwner.Relation;

/**
 * What a node says about who made it, without looking at its subtree: a Bukkit command behind it, the API meta on its
 * wrapped twin, or a Bukkit command inside a server-made Brigadier command; first match wins. The loader table and the
 * plugin tables are made once for one {@link NodePass}. Never calls {@code APICommandMeta.plugin()}. Main thread only.
 */
final class NodeIdentity {
    private final CommandSurface surface;
    private final CommandTarget target;
    private final BiConsumer<String, Throwable> broken;
    private final Map<ClassLoader, Plugin> loaders;
    private final Set<Plugin> live = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<PluginMeta, Plugin> byMeta = new IdentityHashMap<>();

    /** @param broken told the label and the cause when a command that is not the target's cannot say whose it is */
    NodeIdentity(CommandSurface surface, CommandTarget target, BiConsumer<String, Throwable> broken) {
        this.broken = broken;
        this.surface = surface;
        this.target = target;
        this.loaders = surface.loaders();
        for (var plugin : surface.plugins()) {
            live.add(plugin);
            byMeta.put(plugin.getPluginMeta(), plugin);
        }
    }

    /** The loaded plugin whose loader, library loader included, defined the class of the code object, or null. */
    Plugin pluginOwning(Object code) {
        var loader = code.getClass().getClassLoader();
        return loader == null ? null : loaders.get(loader);
    }

    /** The classification by who made the node, or null when the node says nothing. */
    Info of(CommandNode<CommandSourceStack> node) {
        CommandNode<?> wrapped = node.wrappedCached;
        CommandNode<?> self = node;
        Command command = null;
        if (wrapped instanceof BukkitCommandNode bukkit) command = bukkit.getBukkitCommand();
        else if (self instanceof BukkitCommandNode bukkit) command = bukkit.getBukkitCommand();
        if (command != null) return ofBukkit(command, node.getName());
        if (wrapped != null && wrapped.apiCommandMeta != null) return ofApi(wrapped.apiCommandMeta);
        Object brigadier = node.getCommand();
        if (brigadier instanceof BukkitCommandNode.BukkitBrigCommand) {
            var behind = surface.commandBehind(brigadier);
            if (behind != null) return ofBukkit(behind, node.getName());
        }
        return null;
    }

    /** What the command itself says. It may be code of any plugin: one that throws says nothing. */
    private Plugin pluginOf(Command command, String label) {
        if (!(command instanceof PluginIdentifiableCommand identifiable)) return null;
        try {
            return identifiable.getPlugin();
        } catch (RuntimeException | LinkageError e) {
            if (!target.classOwned(command)) broken.accept(label, e);
            return null;
        }
    }

    /** Whether {@link #of} says that the node is the target's, without saying more. */
    boolean target(CommandNode<CommandSourceStack> node) {
        CommandNode<?> wrapped = node.wrappedCached;
        CommandNode<?> self = node;
        Command command = null;
        if (wrapped instanceof BukkitCommandNode bukkit) command = bukkit.getBukkitCommand();
        else if (self instanceof BukkitCommandNode bukkit) command = bukkit.getBukkitCommand();
        if (command != null) return bukkit(command, node.getName());
        if (wrapped != null && wrapped.apiCommandMeta != null) {
            var meta = wrapped.apiCommandMeta.pluginMeta();
            return meta != null && sameMeta(meta);
        }
        var info = of(node);
        return info != null && info.target();
    }

    private boolean bukkit(Command command, String label) {
        if (command instanceof FormattedCommandAlias) return false;
        Plugin plugin = pluginOf(command, label);
        return target.classOwned(command) || plugin != null && target.owns(plugin);
    }

    private Info ofBukkit(Command command, String label) {
        if (command instanceof FormattedCommandAlias) return new Info(Kind.ALIAS, Relation.NONE, null, null, command);
        Plugin plugin = pluginOf(command, label);
        if (target.classOwned(command) || (plugin != null && target.owns(plugin))) {
            return new Info(Kind.BUKKIT, Relation.TARGET, null, null, command);
        }
        var holder = plugin != null && live.contains(plugin) ? plugin : pluginOwning(command);
        if (holder == null) return new Info(Kind.INTERNAL, Relation.NONE, null, null, command);
        return new Info(Kind.BUKKIT, Relation.OTHER, holder, null, command);
    }

    private Info ofApi(APICommandMeta api) {
        var meta = api.pluginMeta();
        if (meta == null) return new Info(Kind.INTERNAL, Relation.NONE, null, null, null);
        if (sameMeta(meta)) return new Info(Kind.API, Relation.TARGET, null, meta, null);
        var holder = byMeta.get(meta);
        if (holder == null) return new Info(Kind.VANILLA, Relation.NONE, null, meta, null);
        return new Info(Kind.API, Relation.OTHER, holder, meta, null);
    }

    /** Equal names count only for a meta object no loaded plugin has: a stale one of the target's earlier instance. */
    private boolean sameMeta(PluginMeta meta) {
        if (meta == target.meta()) return true;
        return meta.getName().equalsIgnoreCase(target.meta().getName()) && byMeta.get(meta) == null;
    }
}
