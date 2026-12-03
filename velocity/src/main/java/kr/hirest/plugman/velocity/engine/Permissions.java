package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.PermissionProvider;
import com.velocitypowered.api.permission.PermissionSubject;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.Player;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.clean.EventCachePurger.LateStep;
import kr.hirest.plugman.velocity.internals.PlayerHandles;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks a plugin that was loaded while the proxy runs for the permissions of the console and of the players that are already
 * there, as the proxy asks at start and at a login. The new provider makes its functions on the plugin's executor; the only
 * work on a player's event loop is the write of one field. A plugin that sets no provider changes nothing. Engine thread,
 * which waits with a bound.
 */
final class Permissions {
    private static final String FIELD = "com.velocitypowered.proxy.connection.client.ConnectedPlayer#permissionFunction";

    private static final int AT_ONCE = 16;

    private final EngineEnv env;
    private final TargetedEvents events;
    private final PlayerHandles players;
    private final boolean off;

    Permissions(EngineEnv env, TargetedEvents events) {
        this.env = env;
        this.events = events;
        players = env.internals().players();
        off = env.internals().absentOptional().contains(FIELD);
    }

    /** After a load: asks for everybody now, and later again for those who were in the middle of their login. */
    void deliverToAll(PluginContainer container, PluginId id, CleanLog log) {
        if (off) return;
        var everyone = new ArrayList<>(env.server().getAllPlayers());
        deliver(container, true, everyone, log);
        var asked = new ArrayList<WeakReference<Player>>();
        for (var player : everyone) asked.add(new WeakReference<>(player));
        var weak = new WeakReference<>(container);
        for (var delay : env.timeouts().askAgain()) {
            try {
                env.tasks().asyncLater(delay, () -> onMain(() -> askAgain(id, weak, asked)));
            } catch (IllegalStateException closing) {
                return;
            }
        }
    }

    private void onMain(Runnable job) {
        try {
            env.tasks().main(job);
        } catch (IllegalStateException closing) {
            // The proxy stops: nobody needs permissions any more.
        }
    }

    /**
     * A player is in the list of players only at the end of the login, long after the proxy asked for the permissions. Who
     * was not in the list at the load, or still has the proxy's default function, was perhaps asked while nobody answered.
     * A function that the plugin itself made is the proof that it was asked. What is scheduled holds weak references only.
     */
    private void askAgain(PluginId id, WeakReference<PluginContainer> weak, List<WeakReference<Player>> asked) {
        var container = weak.get();
        if (container == null || container.getInstance().isEmpty()) return;
        var instance = container.getInstance().get();
        if (env.server().getPluginManager().fromInstance(instance).orElse(null) != container) return;
        var log = new CleanLog(env.text());
        var missed = new ArrayList<Player>();
        for (var player : env.server().getAllPlayers()) {
            var function = players.permissionFunction(player);
            if (CleanTarget.ownedBy(instance.getClass().getClassLoader(), function)) continue;
            var known = asked.stream().anyMatch(reference -> reference.get() == player);
            if (known && function != null && function != players.defaultPermissions().createFunction(player)) continue;
            missed.add(player);
            if (!known) asked.add(new WeakReference<>(player));
        }
        if (!missed.isEmpty()) deliver(container, false, missed, log);
        env.note(id, log);
    }

    /**
     * The late pass of an unload (06-amendments B10): resets the functions that a player who was in the middle of the login
     * kept from the old loader, and asks the plugin that now has the id for them.
     */
    void late(PluginId id, ClassLoader old, CleanLog log) {
        if (off) return;
        var affected = new ArrayList<Player>();
        for (var player : env.server().getAllPlayers()) {
            if (CleanTarget.ownedBy(old, players.permissionFunction(player))) affected.add(player);
        }
        env.cleaners().permissions().clean(old, log);
        if (affected.isEmpty()) return;
        var plugin = env.server().getPluginManager().getPlugin(id.name());
        if (plugin.isPresent() && plugin.get().getInstance().isPresent()) deliver(plugin.get(), false, affected, log);
    }

    private void deliver(PluginContainer container, boolean console, Collection<Player> everyone, CleanLog log) {
        if (off) return;
        var handlers = events.handlers(PermissionsSetupEvent.class, container);
        if (handlers.length == 0) return;
        var deadline = System.nanoTime() + env.timeouts().redeliver().toNanos();
        var slots = new Semaphore(AT_ONCE);
        var work = new ArrayList<CompletableFuture<?>>();
        if (console) {
            var source = env.server().getConsoleCommandSource();
            log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> work.add(ask(container, handlers, source,
                unchanged(players.consolePermissionFunction(source), subject -> PermissionFunction.ALWAYS_TRUE),
                function -> players.setConsolePermissionFunction(source, function), log)));
        }
        var timedOut = new boolean[1];
        for (var player : everyone) {
            log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> {
                var connection = players.connection(player);
                if (timedOut[0] || players.isClosed(connection)) return;
                timedOut[0] = !slots.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (timedOut[0]) return;
                CompletableFuture<?> asking = null;
                try {
                    asking = ask(container, handlers, player, unchanged(players.permissionFunction(player), players.defaultPermissions()),
                        function -> players.eventLoop(connection).execute(() -> players.setPermissionFunction(player, function)), log);
                    work.add(asking);
                } finally {
                    if (asking == null) slots.release();
                    else asking.whenComplete((done, thrown) -> slots.release());
                }
            });
        }
        log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> {
            try {
                CompletableFuture.allOf(work.toArray(CompletableFuture[]::new)).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException slow) {
                timedOut[0] = true;
            }
        });
        if (timedOut[0]) log.residue(MessageKey.RESIDUE_LIFECYCLE_TIMEOUT, "PermissionsSetupEvent", String.valueOf(env.timeouts().redeliver().toSeconds()));
    }

    /** The plugin starts from what the subject has now: another plugin's function must not get lost when it is wrapped. */
    private static PermissionProvider unchanged(PermissionFunction current, PermissionProvider otherwise) {
        return current == null ? otherwise : subject -> current;
    }

    private interface Apply {
        void set(PermissionFunction function);
    }

    private CompletableFuture<?> ask(PluginContainer container, Object[] handlers, PermissionSubject subject, PermissionProvider initial,
                                     Apply apply, CleanLog log) {
        var event = new PermissionsSetupEvent(subject, initial);
        var delivery = events.start(event, handlers, container);
        return delivery.end().thenRunAsync(() -> log.guard(MessageKey.CLEAN_PERMISSION_FUNCTIONS, () -> {
            var failure = delivery.failure();
            if (failure.isPresent()) {
                log.residue(MessageKey.RESIDUE_PLUGIN_ERROR, "PermissionsSetupEvent", PlainCause.text(failure.get()));
                return;
            }
            if (event.getProvider() == initial) return;
            var function = event.createFunction(subject);
            if (function != null) apply.set(function);
        }), job -> onPool(container, job));
    }

    /** Making a function is code of the plugin, which never runs on the engine thread. */
    private void onPool(PluginContainer container, Runnable job) {
        try {
            container.getExecutorService().execute(job);
        } catch (RejectedExecutionException closedByThePlugin) {
            env.tasks().async(job);
        }
    }

    /** The steps of the late pass of an unload; they hold the id only. */
    List<LateStep> lateSteps(PluginId id) {
        return List.of((loader, log) -> late(id, loader, log));
    }
}
