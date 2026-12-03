package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.MiscInternals;
import kr.hirest.plugman.paper.check.MissingInternalException;
import kr.hirest.plugman.paper.check.SchedulerInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.scheduler.BukkitScheduler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/**
 * Design step 5: what {@code disablePlugin} does, done again and by identity, because a disabled plugin skips all of it
 * and because a plugin may have registered after its disable. Cancels the target's tasks in the Bukkit, global and async
 * schedulers (inspecting and cancelling Bukkit tasks is allowed here and in the quiet check only, 06 A28), unregisters
 * its services, event listeners, plugin channels and chunk tickets, and removes its lifecycle handlers by plugin name.
 * Services that another plugin registered with a provider object of the target are removed too; a registration of a
 * service class of the target with a provider of someone else is reported, because it keeps the class. Chunk tickets are
 * only removed, never listed: listing them can load chunks on the main thread. Without a plugin instance (constructor
 * failed) only the lifecycle handlers are removed. The class loaders are closed by the {@link LoaderCloser} afterwards.
 * Each part is guarded on its own. Main thread.
 */
public final class ResidualDisable implements CleanStep {
    /** The server objects this step works on. */
    public record Server(BukkitScheduler bukkit, GlobalRegionScheduler global, AsyncScheduler async, ServicesManager services,
                         Messenger messenger, Supplier<? extends Collection<? extends World>> worlds) {
        public Server {
            Objects.requireNonNull(bukkit, "bukkit");
            Objects.requireNonNull(global, "global");
            Objects.requireNonNull(async, "async");
            Objects.requireNonNull(services, "services");
            Objects.requireNonNull(messenger, "messenger");
            Objects.requireNonNull(worlds, "worlds");
        }

        /** The running server's schedulers, services, messenger and worlds. */
        public static Server live() {
            return new Server(Bukkit.getScheduler(), Bukkit.getGlobalRegionScheduler(), Bukkit.getAsyncScheduler(),
                Bukkit.getServicesManager(), Bukkit.getMessenger(), () -> new ArrayList<>(Bukkit.getWorlds()));
        }
    }

    private final Server server;
    private final MiscInternals misc;
    private final LifecycleHandlers lifecycle;

    public ResidualDisable(Server server, MiscInternals misc, LifecycleHandlers lifecycle) {
        this.server = Objects.requireNonNull(server, "server");
        this.misc = Objects.requireNonNull(misc, "misc");
        this.lifecycle = Objects.requireNonNull(lifecycle, "lifecycle");
    }

    @Override
    public String name() {
        return "residual-disable";
    }

    @Override
    public void run(CleanRun run) {
        var target = run.target();
        var plugin = target.plugin();
        var failures = new Failures();
        failures.attempt(() -> run.count(MessageKey.CLEAN_LIFECYCLE_HANDLERS, lifecycle.removeOwnedByName(target.name())));
        if (plugin != null) {
            for (var part : parts(run, target, plugin)) failures.attempt(part::run);
        }
        failures.rethrow();
    }

    private List<Failures.Item> parts(CleanRun run, TargetRef target, Plugin plugin) {
        return List.of(
            () -> bukkitTasks(run, target, plugin),
            () -> server.global().cancelTasks(plugin),
            () -> server.async().cancelTasks(plugin),
            () -> services(run, target, plugin),
            () -> listeners(run, target),
            () -> channels(run, plugin),
            () -> {
                for (var world : server.worlds().get()) world.removePluginChunkTickets(plugin);
            });
    }

    private void bukkitTasks(CleanRun run, TargetRef target, Plugin plugin) {
        var count = 0;
        for (var task : server.bukkit().getPendingTasks()) if (target.owns(task.getOwner())) count++;
        server.bukkit().cancelTasks(plugin);
        run.count(MessageKey.CLEAN_TASKS, count);
    }

    /**
     * The Bukkit scheduler keeps the last task it took over as the head of its queue, also when that was the cancellation
     * of a plugin's tasks, whose code holds the plugin. Until some plugin queues a task, the old plugin would stay in
     * memory. Cancelling an id that no task has puts a task without a plugin in that place. The async part has a queue of
     * its own, where a cancellation queues nothing: there a task without a plugin is queued, and the cancellation, which
     * comes after it, makes the server read that queue. Main thread, one tick after {@code cancelTasks}. Without the
     * optional members only the first part is done; the start line names them then.
     */
    public static void releaseHead(BukkitScheduler scheduler, SchedulerInternals internals) {
        if (scheduler instanceof CraftScheduler craft) {
            try {
                internals.queueSystemTask(internals.asyncHalf(craft), nothing());
            } catch (MissingInternalException optional) {
                // the async part keeps its last task until the next one comes
            }
        }
        scheduler.cancelTask(Integer.MAX_VALUE);
    }

    /** Does nothing and refers to no class of PlugManX, so the scheduler cannot keep PlugManX in memory either. */
    private static Runnable nothing() {
        var done = new FutureTask<>(() -> null);
        done.cancel(false);
        return done;
    }

    private void services(CleanRun run, TargetRef target, Plugin plugin) {
        var count = server.services().getRegistrations(plugin).size();
        server.services().unregisterAll(plugin);
        run.count(MessageKey.CLEAN_SERVICES, count);
        for (var service : List.copyOf(server.services().getKnownServices())) {
            for (var registration : List.copyOf(server.services().getRegistrations(service))) {
                var provider = registration.getProvider();
                if (target.classOwned(provider)) {
                    server.services().unregister(service, provider);
                    run.count(MessageKey.CLEAN_SERVICES, 1);
                } else if (target.ownsClass(service)) {
                    run.residue(MessageKey.RESIDUE_SERVICE, service.getName());
                }
            }
        }
    }

    /** By identity of the plugin, unlike {@code HandlerList.unregisterAll}, which compares names. */
    private void listeners(CleanRun run, TargetRef target) {
        List<org.bukkit.event.HandlerList> lists;
        var all = misc.handlerLists();
        synchronized (all) {
            lists = new ArrayList<>(all);
        }
        for (var list : lists) {
            for (var registered : list.getRegisteredListeners()) {
                if (!target.owns(registered.getPlugin())) continue;
                list.unregister(registered);
                run.count(MessageKey.CLEAN_LISTENERS, 1);
            }
        }
    }

    private void channels(CleanRun run, Plugin plugin) {
        var count = server.messenger().getIncomingChannels(plugin).size() + server.messenger().getOutgoingChannels(plugin).size();
        server.messenger().unregisterIncomingPluginChannel(plugin);
        server.messenger().unregisterOutgoingPluginChannel(plugin);
        run.count(MessageKey.CLEAN_CHANNELS, count);
    }
}
