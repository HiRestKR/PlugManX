package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.event.EventHandler;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.EventHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Takes the listeners of the target out of the event manager, and out of the handler arrays that events in flight hold.
 *
 * <p>An event that is suspended by another plugin keeps the array it was started with; the proxy drops the cached arrays
 * of the affected event types when listeners go, so the arrays are collected first, immediately before
 * {@code unregisterListeners}, and every element of the target in them is replaced by a no-op registration of the
 * virtual {@code velocity} plugin with the same order and async type. The chain then goes on past it. Every pass takes
 * a fresh snapshot. The container is passed to the proxy, never the instance, because the instance may be gone from
 * the plugin registry by then. Engine thread; idempotent; an error on one array element is recorded and the next runs.
 */
public final class ListenerCleaner {
    /** Registrations removed from the manager, and elements of in-flight arrays replaced. */
    public record Result(int unregistered, int neutralised) {
    }

    private static final String VIRTUAL = "velocity";
    private static final EventHandler<Object> NO_OP = event -> {
    };

    private final EventHandles events;
    private final EventManager manager;
    private final PluginManager plugins;

    public ListenerCleaner(VelocityInternals internals, EventManager manager, PluginManager plugins) {
        events = internals.events();
        this.manager = Objects.requireNonNull(manager, "manager");
        this.plugins = Objects.requireNonNull(plugins, "plugins");
    }

    public Result clean(CleanTarget target, CleanLog log) {
        var arrays = new ArrayList<Object[]>();
        var before = new int[1];
        var after = new int[1];
        log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> arrays.addAll(inFlight(target)));
        log.guard(MessageKey.CLEAN_LISTENERS, () -> before[0] = registered(target));
        log.guard(MessageKey.CLEAN_LISTENERS, () -> manager.unregisterListeners(target.container()));
        after[0] = before[0];
        log.guard(MessageKey.CLEAN_LISTENERS, () -> after[0] = registered(target));
        var neutralised = neutralise(target, arrays, log);
        var afterwards = new ArrayList<Object[]>();
        log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> afterwards.addAll(inFlight(target)));
        neutralised += neutralise(target, afterwards, log);
        var unregistered = Math.max(0, before[0] - after[0]);
        log.count(MessageKey.CLEAN_LISTENERS, unregistered);
        log.count(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, neutralised);
        return new Result(unregistered, neutralised);
    }

    /** Registrations of the target in the manager plus cached handler arrays that still hold one of its elements. */
    public int remaining(CleanTarget target) {
        return registered(target) + inFlight(target).size();
    }

    private int neutralise(CleanTarget target, List<Object[]> arrays, CleanLog log) {
        if (arrays.isEmpty()) return 0;
        var virtual = plugins.getPlugin(VIRTUAL);
        if (virtual.isEmpty()) {
            log.failure(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, new IllegalStateException("the virtual plugin " + VIRTUAL + " is not registered"));
            return 0;
        }
        var replaced = new int[1];
        for (var array : arrays) {
            for (var i = 0; i < array.length; i++) {
                var index = i;
                log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> {
                    var registration = array[index];
                    if (registration == null || events.plugin(registration) != target.container()) return;
                    events.replaceHandler(array, index, events.newRegistration(virtual.get(), events.order(registration),
                        events.eventType(registration), null, NO_OP, events.asyncType(registration)));
                    replaced[0]++;
                });
            }
        }
        return replaced[0];
    }

    /** The handler arrays in the proxy's cache that hold an element of the target; they are the ones events in flight share. */
    private List<Object[]> inFlight(CleanTarget target) {
        var found = new ArrayList<Object[]>();
        for (var cache : Snapshots.copy(() -> events.handlersCache(manager).asMap().values())) {
            var array = events.handlers(cache);
            for (var registration : array) {
                if (registration != null && events.plugin(registration) == target.container()) {
                    found.add(array);
                    break;
                }
            }
        }
        return found;
    }

    private int registered(CleanTarget target) {
        var count = 0;
        for (var registration : Snapshots.copy(() -> events.handlersByType(manager).values())) {
            if (events.plugin(registration) == target.container()) count++;
        }
        return count;
    }
}
