package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.clean.CleanVerifier;
import kr.hirest.plugman.velocity.clean.CleanVerifier.Verified;

import java.io.Closeable;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Takes a plugin out of the proxy with the cleaners, in the order of their package description; an unload and the cleanup
 * of a failed load are the same. Every step is guarded and recorded in the log, so it always runs to the end. Engine thread;
 * blocks as the cleaners do, and for the plugin's own shutdown handlers up to their timeouts.
 */
final class Teardown {
    /**
     * @param force       the operation was forced: packet registries are cleaned too
     * @param lifecycle   the handlers of the shutdown events, taken before the listeners go; none when the plugin got no init
     * @param drain       handlers that still run get their moment to end
     * @param loginPath   see {@code Drain.await}
     * @param uniqueNames see {@code Drain.uniqueNames}; asked for once, when it is needed
     * @param unownedBars whether boss bars without an owner are reported
     */
    record Mode(boolean force, Lifecycle lifecycle, boolean drain, boolean loginPath, Supplier<Set<String>> uniqueNames, boolean unownedBars) {
        static Mode failedLoad(boolean force, Lifecycle lifecycle) {
            return new Mode(force, lifecycle, false, false, Set::of, false);
        }
    }

    /** The plugin's handlers of {@code ProxyPreShutdownEvent} and {@code ProxyShutdownEvent}. */
    record Lifecycle(Object[] preShutdown, Object[] shutdown) {
        static final Lifecycle NONE = new Lifecycle(new Object[0], new Object[0]);

        static Lifecycle of(TargetedEvents events, PluginContainer container) {
            return new Lifecycle(events.handlers(ProxyPreShutdownEvent.class, container), events.handlers(ProxyShutdownEvent.class, container));
        }

        /** These handlers, and the ones of {@code more} that are not among them. */
        Lifecycle and(Lifecycle more) {
            return new Lifecycle(join(preShutdown, more.preShutdown), join(shutdown, more.shutdown));
        }

        Lifecycle preShutdownOnly() {
            return new Lifecycle(preShutdown, new Object[0]);
        }

        private static Object[] join(Object[] first, Object[] more) {
            Set<Object> all = Collections.newSetFromMap(new IdentityHashMap<>());
            var joined = new ArrayList<>();
            for (var array : new Object[][] {first, more}) {
                for (var handler : array) if (all.add(handler)) joined.add(handler);
            }
            return joined.toArray();
        }
    }

    private final EngineEnv env;
    private final TargetedEvents events;
    private final Permissions permissions;

    Teardown(EngineEnv env, TargetedEvents events, Permissions permissions) {
        this.env = env;
        this.events = events;
        this.permissions = permissions;
    }

    Verified run(CleanTarget target, Mode mode, StepRecorder rec, CleanLog log) {
        var id = new PluginId(target.id());
        try (var scope = rec.enter(Step.DISABLE, id)) {
            disable(target, id, mode, rec, log);
        }
        try (var scope = rec.enter(Step.CLEAN, id)) {
            clean(target, id, mode, rec, log);
        }
        try (var scope = rec.enter(Step.VERIFY_CLEAN, id)) {
            return new CleanVerifier(env.cleaners()).verify(target, mode.force(), log);
        }
    }

    private void disable(CleanTarget target, PluginId id, Mode mode, StepRecorder rec, CleanLog log) {
        var c = env.cleaners();
        registrations(target, Step.DISABLE, id, rec, log);
        if (mode.drain()) {
            try (var wait = rec.waiting(Step.DISABLE, id)) {
                c.drain().await(target, mode.uniqueNames().get(), mode.loginPath(), log);
            }
        }
        tell(mode.lifecycle(), target.container(), Step.DISABLE, id, rec, log);
        c.registries().closeGate(target, log);
        registrations(target, Step.DISABLE, id, rec, log);
    }

    private void clean(CleanTarget target, PluginId id, Mode mode, StepRecorder rec, CleanLog log) {
        var c = env.cleaners();
        try (var wait = rec.waiting(Step.CLEAN, id)) {
            part(rec, id, "tasks", () -> c.tasks().clean(target, log));
            part(rec, id, "executor", () -> c.executors().retire(target, log));
        }
        registrations(target, Step.CLEAN, id, rec, log);
        try (var wait = rec.waiting(Step.CLEAN, id)) {
            part(rec, id, "tasks", () -> c.tasks().clean(target, log));
            part(rec, id, "permissions", () -> c.permissions().clean(target, log));
        }
        if (mode.force()) part(rec, id, "packets", () -> c.packets().clean(target, log));
        log.guard(MessageKey.CLEAN_STATE_KEEPERS, () -> log.count(MessageKey.CLEAN_STATE_KEEPERS, PlugManBridge.forget(target.loader())));
        part(rec, id, "statics", () -> {
            var statics = c.statics().clean(target, log);
            if (mode.unownedBars() && statics.unownedBossBars() > 0) log.residue(MessageKey.RESIDUE_BOSS_BAR, statics.unownedBossBars());
        });
        part(rec, id, "registries", () -> c.registries().clean(target, log));
        part(rec, id, "event-caches", () -> c.caches().purge(target, log));
        c.caches().purgeLater(env.tasks(), env.timeouts().latePass(), target, log, () -> new CleanLog(env.text()),
            permissions.lateSteps(id), late -> env.note(id, late));
        part(rec, id, "jdbc", () -> c.jdbc().deregister(target, log));
        part(rec, id, "class-loader", () -> close(target.loader(), target.id(), log));
    }

    private static void part(StepRecorder rec, PluginId id, String name, Runnable cleaner) {
        DebugSteps.part(rec, Step.CLEAN, id, name, cleaner);
    }

    private void registrations(CleanTarget target, Step step, PluginId id, StepRecorder rec, CleanLog log) {
        DebugSteps.part(rec, step, id, "commands", () -> env.cleaners().commands().clean(target, log));
        DebugSteps.part(rec, step, id, "listeners", () -> env.cleaners().listeners().clean(target, log));
    }

    /** Closes a plugin class loader, which also takes it out of the proxy's set. */
    static void close(ClassLoader loader, String file, CleanLog log) {
        try {
            ((Closeable) loader).close();
        } catch (Throwable thrown) {
            log.residue(MessageKey.RESIDUE_CLOSE, file, PlainCause.text(thrown));
        }
    }

    /** Sends the shutdown events to one plugin and waits for it with a bound. */
    void tell(Lifecycle lifecycle, PluginContainer container, Step step, PluginId id, StepRecorder rec, CleanLog log) {
        tell(new ProxyPreShutdownEvent(), lifecycle.preShutdown(), env.timeouts().preShutdown(), container, step, id, rec, log);
        tell(new ProxyShutdownEvent(), lifecycle.shutdown(), env.timeouts().shutdown(), container, step, id, rec, log);
    }

    private void tell(Object event, Object[] handlers, Duration timeout, PluginContainer container, Step step, PluginId id, StepRecorder rec, CleanLog log) {
        if (handlers.length == 0) return;
        var name = event.getClass().getSimpleName();
        log.guard(MessageKey.CLEAN_LISTENERS, () -> {
            TargetedEvents.Delivery delivery;
            boolean done;
            try (var code = rec.pluginCode(step, id)) {
                delivery = events.start(event, handlers, container);
                done = delivery.await(timeout);
            }
            if (!done) log.residue(MessageKey.RESIDUE_LIFECYCLE_TIMEOUT, name, String.valueOf(timeout.toSeconds()));
            delivery.failure().ifPresent(failure -> log.residue(MessageKey.RESIDUE_PLUGIN_ERROR, name, PlainCause.text(failure)));
        });
    }
}
