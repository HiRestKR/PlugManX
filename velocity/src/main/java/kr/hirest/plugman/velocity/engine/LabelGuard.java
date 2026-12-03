package kr.hirest.plugman.velocity.engine;

import com.mojang.brigadier.tree.CommandNode;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.clean.CommandOwner;
import kr.hirest.plugman.velocity.clean.CommandOwner.Ownership;
import kr.hirest.plugman.velocity.internals.CommandHandles;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Keeps a plugin that is being loaded from taking the aliases of others (rule 11, 06-amendments B4). The proxy replaces
 * the alias silently, so every alias is remembered with its meta and node before the plugin is constructed. Afterwards an
 * alias that now belongs to the new plugin and that another live plugin had is given back, both parts, under the write lock.
 * The proxy's own commands ({@code velocity}) may be taken over, as at start. When the load fails, everything the new
 * plugin took or registered goes back, the proxy's commands too.
 *
 * <p>Engine thread. Holds commands of other plugins, so it lives as long as the load and {@link #forget} drops a plugin
 * that goes meanwhile.
 */
final class LabelGuard {
    private static final String VIRTUAL = "velocity";

    private record Before(CommandMeta meta, CommandNode<CommandSource> node) {
    }

    private final CommandHandles commands;
    private final CommandManager manager;
    private final PluginManager plugins;
    private final CommandOwner owner;
    private final Map<String, Before> before = new HashMap<>();

    /** Remembers the alias table as it is now. */
    LabelGuard(CommandHandles commands, CommandManager manager, PluginManager plugins, CommandOwner owner) {
        this.commands = Objects.requireNonNull(commands, "commands");
        this.manager = Objects.requireNonNull(manager, "manager");
        this.plugins = Objects.requireNonNull(plugins, "plugins");
        this.owner = Objects.requireNonNull(owner, "owner");
        var read = commands.lock(manager).readLock();
        read.lock();
        try {
            var root = commands.dispatcher(manager).getRoot();
            commands.commandMetas(manager).forEach((alias, meta) -> {
                var node = root.getChild(alias);
                if (node != null) before.put(alias, new Before(meta, node));
            });
        } finally {
            read.unlock();
        }
    }

    /** Gives back what {@code target} took from other live plugins; counts them. Idempotent. */
    int restore(CleanTarget target, CleanLog log) {
        var restored = new int[1];
        for (var entry : Map.copyOf(before).entrySet()) {
            log.guard(MessageKey.CLEAN_DISPLACED_LABELS, () -> {
                if (changed(entry.getKey(), entry.getValue()) && ownedByOther(target, entry.getValue())
                    && giveBack(target, entry.getKey(), entry.getValue(), false)) restored[0]++;
            });
        }
        log.count(MessageKey.CLEAN_DISPLACED_LABELS, restored[0]);
        return restored[0];
    }

    /** After a failed load: gives everything back, and removes new aliases that name another object of the target. */
    void rollback(CleanTarget target, CleanLog log) {
        restore(target, log);
        for (var entry : Map.copyOf(before).entrySet()) {
            log.guard(MessageKey.CLEAN_DISPLACED_LABELS, () -> {
                if (changed(entry.getKey(), entry.getValue()) && ofProxy(entry.getValue())) giveBack(target, entry.getKey(), entry.getValue(), true);
            });
        }
        log.guard(MessageKey.CLEAN_COMMANDS, () -> log.count(MessageKey.CLEAN_COMMANDS, removeForeignObjects(target)));
    }

    /** The plugin is being unloaded: its commands are not held any longer. */
    void forget(CleanTarget gone) {
        before.values().removeIf(entry -> entry.meta().getPlugin() == null ? owner.owns(gone, entry.meta(), entry.node())
            : gone.holds(entry.meta().getPlugin()));
    }

    private boolean changed(String alias, Before entry) {
        return manager.getCommandMeta(alias) != entry.meta();
    }

    private boolean giveBack(CleanTarget target, String alias, Before entry, boolean alsoWhenGone) {
        var write = commands.lock(manager).writeLock();
        write.lock();
        try {
            var root = commands.dispatcher(manager).getRoot();
            var metas = commands.commandMetas(manager);
            var current = metas.get(alias);
            if (current == null ? !alsoWhenGone : !ofTarget(target, current, root.getChild(alias))) return false;
            root.removeChildByName(alias);
            root.addChild(entry.node());
            metas.put(alias, entry.meta());
            return true;
        } finally {
            write.unlock();
        }
    }

    /** A constructor that throws can have named its half-made object as the plugin; that object is not the target's instance. */
    private int removeForeignObjects(CleanTarget target) {
        var removed = 0;
        var write = commands.lock(manager).writeLock();
        for (var alias : new ArrayList<>(manager.getAliases())) {
            write.lock();
            try {
                var meta = manager.getCommandMeta(alias);
                if (meta == null || target.holds(meta.getPlugin()) || !target.owns(meta.getPlugin())) continue;
                manager.unregister(alias);
                removed++;
            } finally {
                write.unlock();
            }
        }
        return removed;
    }

    private boolean ofTarget(CleanTarget target, CommandMeta meta, CommandNode<CommandSource> node) {
        return target.owns(meta.getPlugin()) || owner.owns(target, meta, node);
    }

    private boolean ofProxy(Before entry) {
        return entry.meta().getPlugin() != null && containerOf(entry.meta().getPlugin()) != null
            && containerOf(entry.meta().getPlugin()).getDescription().getId().equals(VIRTUAL);
    }

    /** Whether a live plugin, neither the target nor the proxy, has the command. An undecidable owner counts as one. */
    private boolean ownedByOther(CleanTarget target, Before entry) {
        var plugin = entry.meta().getPlugin();
        if (plugin != null) {
            var container = containerOf(plugin);
            return container != null && container != target.container() && !container.getDescription().getId().equals(VIRTUAL);
        }
        for (var container : plugins.getPlugins()) {
            if (container == target.container() || container.getInstance().isEmpty() || container.getDescription().getId().equals(VIRTUAL)) continue;
            if (owner.ownership(CleanTarget.of(container), entry.meta(), entry.node()) != Ownership.OTHER) return true;
        }
        return false;
    }

    /** The live container of a plugin object or container; null when it is not loaded (any more). */
    private PluginContainer containerOf(Object plugin) {
        for (var container : plugins.getPlugins()) {
            if (container == plugin || container.getInstance().orElse(null) == plugin) return container;
        }
        return null;
    }
}
