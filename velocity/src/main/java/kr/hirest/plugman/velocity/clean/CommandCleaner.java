package kr.hirest.plugman.velocity.clean;

import com.mojang.brigadier.tree.CommandNode;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.clean.CommandOwner.Ownership;
import kr.hirest.plugman.velocity.internals.CommandHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Lock;

/**
 * Removes the commands of the target. Each alias is removed alone: its meta is compared again under the write lock, then
 * {@code unregister(alias)} runs, so another plugin that registered the same alias is never touched ({@code unregister} of a
 * meta compares aliases only and would take its commands too). Root nodes that no alias refers to are removed the same way.
 * A command whose owner is {@link Ownership#UNKNOWN} is never removed, and neither is a root of another plugin that holds objects
 * of the target; one residue per call says how many there are. A root under a meta that names the target is unregistered unless
 * its wrappers prove another plugin. The
 * alias table and the root children are copied under the read lock, the removals take the write lock for one alias at a
 * time. Engine thread; idempotent; an error of one alias is recorded and the next one runs.
 */
public final class CommandCleaner {
    /** Aliases removed, orphan root nodes removed, and commands whose owner could not be decided. */
    public record Result(int aliases, int roots, int unknown) {
        public Result(int aliases, int roots) {
            this(aliases, roots, 0);
        }
    }

    private static final int NAMED = 5;

    private record Entry(String alias, CommandMeta meta) {
    }

    private final CommandHandles commands;
    private final CommandManager manager;
    private final CommandOwner owner;

    public CommandCleaner(VelocityInternals internals, CommandManager manager, CommandOwner owner) {
        commands = internals.commands();
        this.manager = Objects.requireNonNull(manager, "manager");
        this.owner = Objects.requireNonNull(owner, "owner");
    }

    public Result clean(CleanTarget target, CleanLog log) {
        var write = commands.lock(manager).writeLock();
        var root = commands.dispatcher(manager).getRoot();
        var metas = commands.commandMetas(manager);
        var removed = new int[2];
        var unknown = new ArrayList<String>();
        var table = new ArrayList<Entry>();
        var nodes = new ArrayList<CommandNode<CommandSource>>();
        log.guard(MessageKey.CLEAN_COMMANDS, () -> table.addAll(aliasTable()));
        log.guard(MessageKey.CLEAN_COMMAND_CHILDREN, () -> nodes.addAll(rootNodes()));
        for (var entry : table) {
            log.guard(MessageKey.CLEAN_COMMANDS, () -> {
                switch (owner.ownership(target, entry.meta(), root.getChild(entry.alias()))) {
                    case TARGET -> removed[0] += removeAlias(target, entry, write, log);
                    case UNKNOWN -> unknown.add(entry.alias());
                    case OTHER -> {
                        if (entry.meta().getPlugin() == null && owner.foreignHoldingTarget(target, root.getChild(entry.alias()))) unknown.add(entry.alias());
                    }
                }
            });
        }
        for (var child : nodes) {
            log.guard(MessageKey.CLEAN_COMMAND_CHILDREN, () -> {
                if (metas.containsKey(child.getName())) return;
                switch (owner.ownershipOfNode(target, child)) {
                    case TARGET -> removed[1] += removeRoot(target, child, write, log);
                    case UNKNOWN -> unknown.add(child.getName());
                    case OTHER -> {
                        if (owner.foreignHoldingTarget(target, child)) unknown.add(child.getName());
                    }
                }
            });
        }
        log.count(MessageKey.CLEAN_COMMANDS, removed[0]);
        log.count(MessageKey.CLEAN_COMMAND_CHILDREN, removed[1]);
        if (!unknown.isEmpty()) {
            var named = unknown.size() > NAMED ? String.join(", ", unknown.subList(0, NAMED)) + ", ..." : String.join(", ", unknown);
            log.residue(MessageKey.RESIDUE_REMAINING, MessageKey.CLEAN_COMMANDS, unknown.size(), named);
        }
        return new Result(removed[0], removed[1], unknown.size());
    }

    /** How many aliases and orphan root nodes of the target are still registered. */
    public int remaining(CleanTarget target) {
        var root = commands.dispatcher(manager).getRoot();
        var metas = commands.commandMetas(manager);
        var found = 0;
        for (var entry : aliasTable()) {
            if (owner.owns(target, entry.meta(), root.getChild(entry.alias()))) found++;
        }
        for (var child : rootNodes()) {
            if (!metas.containsKey(child.getName()) && owner.ownsNode(target, child)) found++;
        }
        return found;
    }

    private int removeAlias(CleanTarget target, Entry entry, Lock write, CleanLog log) {
        var removed = new int[1];
        log.guard(MessageKey.CLEAN_COMMANDS, () -> {
            write.lock();
            try {
                var root = commands.dispatcher(manager).getRoot();
                var current = manager.getCommandMeta(entry.alias());
                var node = root.getChild(entry.alias());
                if (current != entry.meta() || owner.ownership(target, current, node) != Ownership.TARGET) return;
                if (current.getPlugin() == null || !owner.provenForeign(target, node)) {
                    manager.unregister(entry.alias());
                } else {
                    // the proxy registers the node under the lock and the meta after it: another plugin's node may already be in
                    // while the alias still shows the target's meta; only that meta goes, by identity
                    commands.commandMetas(manager).computeIfPresent(entry.alias(), (alias, meta) -> meta == current ? null : meta);
                }
                removed[0] = 1;
            } finally {
                write.unlock();
            }
        });
        return removed[0];
    }

    private int removeRoot(CleanTarget target, CommandNode<CommandSource> child, Lock write, CleanLog log) {
        var removed = new int[1];
        log.guard(MessageKey.CLEAN_COMMAND_CHILDREN, () -> {
            write.lock();
            try {
                var root = commands.dispatcher(manager).getRoot();
                if (root.getChild(child.getName()) != child || owner.ownershipOfNode(target, child) != Ownership.TARGET) return;
                root.removeChildByName(child.getName());
                removed[0] = 1;
            } finally {
                write.unlock();
            }
        });
        return removed[0];
    }

    /** The alias table, copied under the read lock. */
    private List<Entry> aliasTable() {
        var read = commands.lock(manager).readLock();
        var copy = new ArrayList<Entry>();
        read.lock();
        try {
            commands.commandMetas(manager).forEach((alias, meta) -> copy.add(new Entry(alias, meta)));
        } finally {
            read.unlock();
        }
        return copy;
    }

    private List<CommandNode<CommandSource>> rootNodes() {
        var read = commands.lock(manager).readLock();
        read.lock();
        try {
            return new ArrayList<>(commands.dispatcher(manager).getRoot().getChildren());
        } finally {
            read.unlock();
        }
    }
}
