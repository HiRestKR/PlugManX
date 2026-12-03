package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.APICommandMeta;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;
import org.bukkit.command.FormattedCommandAlias;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Says whose a root node of the server's command tree is. Reads the node's own fields and its subtree only: it never
 * asks the API mirror (which creates caches while it is read) and never calls {@code APICommandMeta.plugin()} (which
 * fails once a plugin left the name table). Meta objects are compared by identity.
 *
 * <p>First match wins: (a) a Bukkit command behind the node, (b) API meta on the node's wrapped twin, (c) a Bukkit
 * command inside a server-made Brigadier command, (d) code of the node or of its subtree defined by the target's
 * loaders. The owner of a node that has no identity is decided by the loaders of its own code, never by its
 * descendants: a vanilla tree with a child of another plugin is still vanilla. Brigadier nodes compare by content, so
 * every set here is an identity set. Main thread only.
 */
public final class NodeOwner {
    /** How the node got into the tree. */
    public enum Kind {
        /** A Bukkit command (plugin.yml or the command map), also a copy made from one. */
        BUKKIT,
        /** A commands.yml alias; the server gives it absolute priority. */
        ALIAS,
        /** Registered through the Brigadier API by a plugin. */
        API,
        /** Registered through the Brigadier API by the server itself, or a Bukkit command nobody owns. */
        INTERNAL,
        /** Put into the dispatcher directly by plugin code. */
        RAW,
        /** Nothing identifies a plugin: a vanilla command or one whose owner is gone. */
        VANILLA
    }

    /** How the node relates to the target. */
    public enum Relation {
        /** The whole node belongs to the target. */
        TARGET,
        /** The node stays, but code of the target sits on it or below it: its children are pruned, its command cleared. */
        MIXED,
        /** Another loaded plugin owns it. */
        OTHER,
        /** No loaded plugin owns it. */
        NONE
    }

    /** {@code owner} is the other loaded plugin, {@code meta} the API meta's plugin meta, {@code command} the Bukkit command; each may be null. */
    public record Info(Kind kind, Relation relation, Plugin owner, PluginMeta meta, Command command) {
        public boolean target() {
            return relation == Relation.TARGET;
        }
    }


    private static final Predicate<?> DEFAULT_REQUIREMENT = LiteralArgumentBuilder.literal("x").build().getRequirement();

    private final CommandSurface surface;

    public NodeOwner(CommandSurface surface) {
        this.surface = surface;
    }

    /** A target that owns nothing: for asking who owns a node without a plugin in mind. */
    private static final CommandTarget NOBODY = new CommandTarget() {
        private final PluginMeta meta = new org.bukkit.plugin.PluginDescriptionFile("-", "0", "-");

        @Override
        public PluginMeta meta() {
            return meta;
        }

        @Override
        public Plugin plugin() {
            return null;
        }

        @Override
        public boolean classOwned(Object o) {
            return false;
        }

        @Override
        public boolean owns(Plugin p) {
            return false;
        }
    };

    /** A target that owns nothing. */
    static CommandTarget nobody() {
        return NOBODY;
    }

    /** The loaded plugin that owns the node, or null (a node of the server, of an alias, or of nobody who is loaded). */
    public Plugin ownerOf(CommandNode<CommandSourceStack> node) {
        return new NodePass(surface, NOBODY).classify(node).owner();
    }

    /** A classification session for one target: the loader table and the subtree summaries are made once and reused. */
    public NodePass pass(CommandTarget target) {
        return new NodePass(surface, target);
    }

    /** Classifies one child of the server's root node. For many nodes use {@link #pass}. */
    public Info classify(CommandNode<CommandSourceStack> node, CommandTarget target) {
        return new NodePass(surface, target).classify(node);
    }

    /**
     * True when a Bukkit command or the API meta of the node belongs to the target. Cheaper than {@link #classify}: it
     * never looks at the subtree.
     */
    public boolean ownedByIdentity(CommandNode<CommandSourceStack> node, CommandTarget target) {
        var info = new NodePass(surface, target).identity(node);
        return info != null && info.target();
    }

    /** The Bukkit command behind a root node, or null. A node with API meta is never a Bukkit node. */
    public Command bukkitCommand(CommandNode<CommandSourceStack> node) {
        CommandNode<?> self = node;
        if (node.wrappedCached instanceof BukkitCommandNode wrapped) return wrapped.getBukkitCommand();
        if (self instanceof BukkitCommandNode bukkit) return bukkit.getBukkitCommand();
        CommandNode<?> api = node.wrappedCached;
        if (api != null && api.apiCommandMeta != null) return null;
        Object brigadier = node.getCommand();
        return brigadier instanceof BukkitCommandNode.BukkitBrigCommand ? surface.commandBehind(brigadier) : null;
    }

    /** The loaded plugin that has exactly this meta object, or null. */
    public Plugin livePlugin(PluginMeta meta) {
        for (var plugin : surface.plugins()) if (plugin.getPluginMeta() == meta) return plugin;
        return null;
    }

    /** True when the node itself (not its subtree) has a command, requirement, modifier, suggestions or argument type of the target. */
    public static boolean ownCode(CommandNode<?> node, CommandTarget target) {
        if (owned(node.getCommand(), target) || owned(node.getRequirement(), target) || owned(node.getRedirectModifier(), target)) {
            return true;
        }
        return node instanceof ArgumentCommandNode<?, ?> argument
            && (owned(argument.getCustomSuggestions(), target) || owned(argument.getType(), target));
    }

    /** The requirement that Brigadier gives every node that has none. */
    @SuppressWarnings("unchecked")
    static <S> Predicate<S> openRequirement() {
        return (Predicate<S>) DEFAULT_REQUIREMENT;
    }

    /** True for the requirement that Brigadier gives every node that has none. */
    public static boolean defaultRequirement(Object requirement) {
        return requirement == DEFAULT_REQUIREMENT;
    }

    private static boolean owned(Object code, CommandTarget target) {
        return code != null && target.classOwned(code);
    }
}
