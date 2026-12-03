package kr.hirest.plugman.paper.data;

import io.papermc.paper.command.brigadier.ApiMirrorRootNode;
import io.papermc.paper.command.brigadier.PaperCommands;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner;
import io.papermc.paper.plugin.lifecycle.event.registrar.RegistrarEventImpl;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import kr.hirest.plugman.paper.check.CommandInternals;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** The server's command registrar during and after a data reload. Main thread. */
final class LiveRegistrar {
    /** What {@link #state()} remembers. */
    record State(CommandBuildContext context, boolean invalid) {
    }

    private final CommandInternals internals;
    private final LifecycleHandlers handlers;
    private final Supplier<Commands> commands;

    /** @param commands the live command tree, on every call */
    LiveRegistrar(CommandInternals internals, LifecycleHandlers handlers, Supplier<Commands> commands) {
        this.internals = Objects.requireNonNull(internals, "internals");
        this.handlers = Objects.requireNonNull(handlers, "handlers");
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    boolean usesLiveCommands() {
        return PaperCommands.INSTANCE.getDispatcherInternal().getRoot() instanceof ApiMirrorRootNode root
            && root.getDispatcher() == commands.get().getDispatcher();
    }

    State state() {
        return new State(PaperCommands.INSTANCE.getBuildContext(), internals.commandsInvalid());
    }

    void repair(State state) {
        PaperCommands.INSTANCE.setDispatcher(commands.get(), state.context());
        validity(state);
    }

    void validity(State state) {
        if (state.invalid()) PaperCommands.INSTANCE.invalidate();
        else PaperCommands.INSTANCE.setValid();
    }

    /**
     * Plugins with a COMMANDS handler and no command of theirs in the tree, in handler order. One that has some already
     * had its turn, and firing over its nodes would lose its aliases (06 A19).
     */
    List<Plugin> ownersWithoutCommands() {
        var done = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var node : commands.get().getDispatcher().getRoot().getChildren()) {
            // The server notes the plugin on the API side of the node.
            var api = node.wrappedCached;
            if (api != null && api.apiCommandMeta != null && api.apiCommandMeta.pluginMeta() != null) done.add(api.apiCommandMeta.pluginMeta());
        }
        var owners = new ArrayList<Plugin>();
        for (var handler : handlers.all()) {
            if (handler.type() != (Object) LifecycleEvents.COMMANDS || !(handler.owner() instanceof Plugin plugin)) continue;
            if (done.add(plugin.getPluginMeta())) owners.add(plugin);
        }
        return owners;
    }

    /** Runs the COMMANDS handlers of this plugin only; the validity is as before afterwards. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    void fire(Plugin owner) {
        var before = state();
        PaperCommands.INSTANCE.setValid();
        try {
            LifecycleEventRunner.INSTANCE.callEvent((LifecycleEventType) LifecycleEvents.COMMANDS,
                new RegistrarEventImpl.ReloadableImpl<>(PaperCommands.INSTANCE, Plugin.class, ReloadableRegistrarEvent.Cause.RELOAD),
                candidate -> candidate == owner);
        } finally {
            validity(before);
        }
    }
}
