package kr.hirest.plugman.velocity.clean;

import com.google.common.collect.ImmutableSet;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.internals.EventHandles;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Takes the target's classes out of the caches of the event manager and of Guice: the handler caches whose key or
 * registrations belong to the target, the method handles by listener method, the event type tracker's {@code friends}
 * (a key of the target is dropped, a set that holds target classes is rebuilt without them with {@code computeIfPresent},
 * and removed when it is empty) and Guice's line number cache. An event that was in flight can bring a key back, so the
 * same purge runs again later with {@link #purgeLater}, which holds the loader and the container only weakly and, for
 * cleaners made by {@link Cleaners#create}, also sweeps what a thread of the dead plugin registered through its container. Entries are
 * matched by class loader, never by calling methods of the keys. Engine thread; idempotent; an error on one entry is
 * recorded and the next one runs.
 */
public final class EventCachePurger {
    /** A step of the delayed pass besides the purge, for example the permission reset. It must not hold the target. */
    @FunctionalInterface
    public interface LateStep {
        void run(ClassLoader loader, CleanLog log) throws Throwable;
    }

    private static final String LINE_NUMBERS = "com.google.inject.internal.util.StackTraceElements#lineNumbersCache";

    private final EventHandles events;
    private final PluginHandles plugins;
    private final EventManager manager;
    private final boolean noLineNumbers;
    private volatile CommandCleaner sweepCommands;
    private volatile ListenerCleaner sweepListeners;
    private volatile TaskCleaner sweepTasks;

    public EventCachePurger(VelocityInternals internals, EventManager manager) {
        events = internals.events();
        plugins = internals.plugins();
        this.manager = Objects.requireNonNull(manager, "manager");
        noLineNumbers = internals.absentOptional().contains(LINE_NUMBERS);
    }

    /** Gives the delayed pass the cleaners it runs for commands, listeners and tasks; {@link Cleaners#create} does it. */
    void sweepWith(CommandCleaner commands, ListenerCleaner listeners, TaskCleaner tasks) {
        sweepCommands = commands;
        sweepListeners = listeners;
        sweepTasks = tasks;
    }

    public int purge(CleanTarget target, CleanLog log) {
        return purge(target.loader(), target.container(), log);
    }

    /**
     * @param container the target's container, or null for a pass that no longer has it
     * @return how many entries were removed or rebuilt
     */
    public int purge(ClassLoader loader, PluginContainer container, CleanLog log) {
        var n = new int[1];
        log.guard(MessageKey.CLEAN_EVENT_CACHES, () -> n[0] += handlerCaches(loader, container, log, true));
        log.guard(MessageKey.CLEAN_EVENT_CACHES, () -> n[0] += methodHandles(loader, log, true));
        log.guard(MessageKey.CLEAN_EVENT_CACHES, () -> n[0] += friends(loader, log, true));
        log.guard(MessageKey.CLEAN_EVENT_CACHES, () -> n[0] += lineNumbers(loader, log, true));
        log.count(MessageKey.CLEAN_EVENT_CACHES, n[0]);
        return n[0];
    }

    /** How many entries of the caches still belong to the target. */
    public int remaining(ClassLoader loader, PluginContainer container) {
        return handlerCaches(loader, container, null, false) + methodHandles(loader, null, false) + friends(loader, null, false)
            + lineNumbers(loader, null, false);
    }

    /**
     * Runs the given steps and then {@link #purge} after {@code delay}: {@code Tasks.asyncLater}, then {@code Tasks.main}. What is
     * scheduled holds the loader and the container only weakly, so a loader that is collected in between is simply skipped.
     *
     * @param log  the log of the unload: a refusal of the scheduler (tasks already closed) is recorded there, never thrown
     * @param logs creates the log of the late pass
     * @param done receives that log, with the counts and residues of the late pass, when it has run
     */
    public void purgeLater(Tasks tasks, Duration delay, CleanTarget target, CleanLog log, Supplier<CleanLog> logs, List<LateStep> steps,
                           Consumer<CleanLog> done) {
        var loader = target.weakLoader();
        var container = new WeakReference<>(target.container());
        var work = new ArrayList<LateStep>();
        var sweep = lateSweep(target);
        if (sweep != null) work.add(sweep);
        work.addAll(steps);
        log.guard(MessageKey.CLEAN_EVENT_CACHES, () -> tasks.asyncLater(delay, () -> tasks.main(() -> {
            var strong = loader.get();
            if (strong == null) return;
            var late = logs.get();
            for (var step : work) late.guard(MessageKey.CLEAN_EVENT_CACHES, () -> step.run(strong, late));
            purge(strong, container.get(), late);
            done.accept(late);
        })));
    }

    /**
     * Commands, listeners and tasks that a thread of the dead plugin registered through its container after the unload (the
     * plugin manager answers a container with itself, so closing the gate does not stop that). Holds the container weakly.
     */
    private LateStep lateSweep(CleanTarget target) {
        var commands = sweepCommands;
        var listeners = sweepListeners;
        var tasks = sweepTasks;
        if (commands == null || listeners == null || tasks == null) return null;
        var container = new WeakReference<>(target.container());
        return (loader, log) -> {
            var strong = container.get();
            if (strong == null) return;
            var again = CleanTarget.of(strong);
            commands.clean(again, log);
            listeners.clean(again, log);
            tasks.clean(again, log);
        };
    }

    private int handlerCaches(ClassLoader loader, PluginContainer container, CleanLog log, boolean remove) {
        var cache = events.handlersCache(manager).asMap();
        var n = new int[1];
        for (var entry : Snapshots.copy(cache::entrySet)) {
            each(log, () -> {
                if (!cacheOwned(loader, container, entry.getKey(), entry.getValue())) return;
                if (!remove || cache.remove(entry.getKey(), entry.getValue())) n[0]++;
            });
        }
        return n[0];
    }

    private boolean cacheOwned(ClassLoader loader, PluginContainer container, Object key, Object handlers) {
        if (CleanTarget.ownedBy(loader, key)) return true;
        for (var registration : events.handlers(handlers)) {
            if (registration == null) continue;
            if (container != null && events.plugin(registration) == container) return true;
            if (CleanTarget.ownedBy(loader, events.instance(registration)) || CleanTarget.ownedBy(loader, events.handler(registration))
                || CleanTarget.ownedBy(loader, events.eventType(registration))) return true;
        }
        return false;
    }

    private int methodHandles(ClassLoader loader, CleanLog log, boolean remove) {
        var cache = events.untargetedMethodHandlers(manager).asMap();
        var n = new int[1];
        for (var key : Snapshots.copy(cache::keySet)) {
            each(log, () -> {
                if (!CleanTarget.ownedBy(loader, key)) return;
                if (!remove || cache.remove(key) != null) n[0]++;
            });
        }
        return n[0];
    }

    private int friends(ClassLoader loader, CleanLog log, boolean remove) {
        var friends = events.friends(events.eventTypeTracker(manager));
        var n = new int[1];
        for (var key : Snapshots.copy(friends::keySet)) {
            each(log, () -> {
                if (CleanTarget.ownedBy(loader, key)) {
                    if (!remove || friends.remove(key) != null) n[0]++;
                } else if (!remove) {
                    if (holdsOwned(friends.get(key), loader)) n[0]++;
                } else {
                    friends.computeIfPresent(key, (ignored, set) -> {
                        if (!holdsOwned(set, loader)) return set;
                        n[0]++;
                        var kept = ImmutableSet.<Class<?>>builder();
                        for (var type : (Set<?>) set) {
                            if (!CleanTarget.ownedBy(loader, type)) kept.add((Class<?>) type);
                        }
                        var rebuilt = kept.build();
                        return rebuilt.isEmpty() ? null : rebuilt;
                    });
                }
            });
        }
        return n[0];
    }

    private static boolean holdsOwned(Object set, ClassLoader loader) {
        if (!(set instanceof Set<?> types)) return false;
        for (var type : types) {
            if (CleanTarget.ownedBy(loader, type)) return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private int lineNumbers(ClassLoader loader, CleanLog log, boolean remove) {
        if (noLineNumbers) return 0;
        var cache = (ConcurrentMap<Object, Object>) (Map<?, ?>) plugins.lineNumbersCache().asMap();
        var n = new int[1];
        for (var key : Snapshots.copy(cache::keySet)) {
            each(log, () -> {
                if (!CleanTarget.ownedBy(loader, key)) return;
                if (!remove || cache.remove(key) != null) n[0]++;
            });
        }
        return n[0];
    }

    /** Runs one item guarded when there is a log, plainly when the pass only counts. */
    private static void each(CleanLog log, CleanLog.Attempt item) {
        if (log != null) {
            log.guard(MessageKey.CLEAN_EVENT_CACHES, item);
            return;
        }
        try {
            item.run();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable checked) {
            throw new IllegalStateException(checked);
        }
    }
}
