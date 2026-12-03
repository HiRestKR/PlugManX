package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The cleaners of one proxy, made from the proxy's own managers. Hold no plugin: every method of a cleaner takes the
 * {@link CleanTarget} or the loader it works on. See the package description for the order and the rules of the calls.
 */
public record Cleaners(VelocityInternals internals, CommandCleaner commands, ListenerCleaner listeners, EventCachePurger caches,
                       TaskCleaner tasks, ExecutorRetirer executors, RegistryCleaner registries, PermissionCleaner permissions,
                       PacketRegistryCleaner packets, StaticLeftovers statics, JdbcDrivers jdbc, Drain drain,
                       ChannelInitializers initializers) {
    public static Cleaners create(VelocityInternals internals, ProxyServer server) {
        var plugins = server.getPluginManager();
        var events = server.getEventManager();
        var commands = new CommandCleaner(internals, server.getCommandManager(), new CommandOwner(internals));
        var listeners = new ListenerCleaner(internals, events, plugins);
        var tasks = new TaskCleaner(internals, server.getScheduler());
        var caches = new EventCachePurger(internals, events);
        caches.sweepWith(commands, listeners, tasks);
        return new Cleaners(internals, commands, listeners, caches, tasks, new ExecutorRetirer(internals, plugins),
            new RegistryCleaner(internals, plugins), new PermissionCleaner(internals, server), new PacketRegistryCleaner(internals),
            new StaticLeftovers(internals, events, server), new JdbcDrivers(internals), new Drain(),
            new ChannelInitializers(internals, server));
    }

    /** The same cleaners with another check of the netty channel initializers (for a test with a stand-in server). */
    public Cleaners withInitializers(ChannelInitializers replacement) {
        return new Cleaners(internals, commands, listeners, caches, tasks, executors, registries, permissions, packets, statics, jdbc, drain,
            replacement);
    }

    /**
     * The delayed pass of an unload: the same as {@link EventCachePurger#purgeLater}, which cleaners made by {@link #create}
     * also let sweep commands, listeners and tasks that a thread of the dead plugin registered through its container.
     */
    public void purgeLater(Tasks tasks, Duration delay, CleanTarget target, CleanLog log, Supplier<CleanLog> logs,
                           List<EventCachePurger.LateStep> steps, Consumer<CleanLog> done) {
        caches.purgeLater(tasks, delay, target, log, logs, steps, done);
    }
}
