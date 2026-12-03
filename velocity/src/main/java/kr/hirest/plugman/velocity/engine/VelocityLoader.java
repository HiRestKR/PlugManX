package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.CleanTarget;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.platform.ProxyPhase;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Loads a prepared jar as the proxy does at start (03-velocity-design section 3, 06-amendments B4, B6, B11): names and
 * dependencies against the live plugins, class loader, container, Guice, registration, the init event to this plugin only,
 * then its listeners, the events it missed, and the aliases it must not take. Plugin code runs on the plugin's own executor.
 *
 * <p>A failure takes out everything with the cleaners and leaves the plugin REMOVED with its loader closed. Only what the
 * plugin throws is a failure: a constructor that takes long is waited for and reported, an init that takes long leaves the
 * plugin loaded and finishes later. Engine thread.
 */
final class VelocityLoader {
    private static final String DISPLACED = MessageKey.CLEAN_DISPLACED_LABELS.path().substring("clean.".length());

    private final EngineEnv env;
    private final PluginHandles plugins;
    private final PluginManager manager;
    private final Object javaLoader;
    private final TargetedEvents events;
    private final Permissions permissions;
    private final Teardown teardown;
    private final LabelGuards guards;

    VelocityLoader(EngineEnv env, Object javaLoader, TargetedEvents events, Permissions permissions, Teardown teardown, LabelGuards guards) {
        this.env = env;
        plugins = env.internals().plugins();
        manager = env.server().getPluginManager();
        this.javaLoader = javaLoader;
        this.events = events;
        this.permissions = permissions;
        this.teardown = teardown;
        this.guards = guards;
    }

    LoadedPlugin load(VelocityPreparedJar prepared, OpOptions options, StepRecorder rec) throws EngineException {
        var id = prepared.descriptor().id();
        var attempt = new LoadAttempt(prepared, prepared.take());
        var log = new CleanLog(env.text());
        try {
            try (var scope = rec.enter(Step.LOAD, id)) {
                checkNames(prepared);
                attempt.guard = guards.open();
                create(attempt);
                env.loading().begin(id, attempt.loader());
                construct(attempt, id, rec);
                plugins.registerPlugin(manager, attempt.container);
            }
            attempt.step = Step.ENABLE;
            TargetedEvents.Delivery late;
            try (var scope = rec.enter(Step.ENABLE, id)) {
                late = initialise(attempt, id, rec).orElse(null);
                if (late == null) goLive(attempt.container, id, () -> attempt.live = true, rec, log);
            }
            attempt.step = Step.COMMANDS;
            int displaced;
            try (var scope = rec.enter(Step.COMMANDS, id)) {
                displaced = attempt.guard.restore(attempt.target(), log);
            }
            guards.loaded(attempt.guard, attempt.container, late != null);
            if (late != null) later(attempt.container, id, late);
            env.note(id, log);
            return new LoadedPlugin(id, prepared.jar(), List.of(), displaced == 0 ? List.of() : List.of(new CleanCount(DISPLACED, displaced)));
        } catch (Throwable thrown) {
            throw failed(attempt, id, options.force(), thrown, rec);
        } finally {
            env.loading().end();
        }
    }

    /** Core checked this against the plan; here it is checked against the plugins that are there now. */
    private void checkNames(VelocityPreparedJar prepared) throws LoadFailure {
        var descriptor = prepared.descriptor();
        var names = new ArrayList<>(List.of(descriptor.id().name()));
        names.addAll(descriptor.provides());
        for (var name : names) {
            if (manager.isLoaded(name)) throw new LoadFailure(Step.LOAD, env.text().apply(Reason.of(MessageKey.FAILURE_NAME_TAKEN, name)), null);
        }
        var missing = descriptor.required().stream().map(PluginId::name).filter(name -> !manager.isLoaded(name)).sorted().toList();
        if (!missing.isEmpty()) {
            throw new LoadFailure(Step.LOAD, env.text().apply(
                Reason.of(MessageKey.FAILURE_MISSING_DEPENDENCY, descriptor.id().name(), String.join(", ", missing))), null);
        }
    }

    private void create(LoadAttempt attempt) throws ClassNotFoundException {
        plugins.joinLoaders(attempt.loader());
        attempt.main = attempt.loader().loadClass(attempt.prepared.descriptor().mainClass());
        var description = plugins.createDescription(javaLoader, attempt.contents.candidate(), attempt.main);
        attempt.container = plugins.newContainer(description);
    }

    /** Waits as long as the constructor runs: an instance is needed to go on, and a thread that is inside forbids going back. */
    private void construct(LoadAttempt attempt, PluginId id, StepRecorder rec) throws LoadFailure {
        var container = attempt.container;
        var own = plugins.createModule(javaLoader, container);
        var common = new CommonModule(env.server(), container);
        var end = new CompletableFuture<Optional<PlainCause>>();
        Optional<PlainCause> failure;
        try (var code = rec.pluginCode(Step.LOAD, id)) {
            container.getExecutorService().execute(() -> {
                try {
                    plugins.createPlugin(javaLoader, container, own, common);
                    end.complete(Optional.empty());
                } catch (Throwable thrown) {
                    end.complete(Optional.of(PlainCause.of(thrown)));
                }
            });
            failure = awaitConstructor(end, id);
        }
        if (failure.isPresent()) throw new LoadFailure(Step.LOAD, PlainCause.text(failure.get()), failure.get());
        if (container.getInstance().isEmpty()) throw new LoadFailure(Step.LOAD, env.problem(EngineProblem.NO_INSTANCE), null);
    }

    private Optional<PlainCause> awaitConstructor(CompletableFuture<Optional<PlainCause>> end, PluginId id) throws LoadFailure {
        var waited = env.timeouts().construct();
        while (true) {
            try {
                return end.get(env.timeouts().construct().toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException running) {
                stillInitialising(id, waited);
                waited = waited.plus(env.timeouts().construct());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LoadFailure(Step.LOAD, env.problem(EngineProblem.INTERRUPTED), PlainCause.of(e));
            } catch (ExecutionException e) {
                return Optional.of(PlainCause.of(e.getCause()));
            }
        }
    }

    /**
     * Delivers the init event while the main instance listens to nothing else (06-amendments B6): its handlers are
     * registered only to be put into an array, and come back after the init.
     *
     * @return the dispatch that still runs when the init takes too long
     */
    private Optional<TargetedEvents.Delivery> initialise(LoadAttempt attempt, PluginId id, StepRecorder rec) throws LoadFailure {
        var container = attempt.container;
        var instance = container.getInstance().orElseThrow();
        env.internals().events().registerInternally(env.server().getEventManager(), container, instance);
        var handlers = events.handlers(ProxyInitializeEvent.class, container);
        attempt.lifecycle = Teardown.Lifecycle.of(events, container);
        env.server().getEventManager().unregisterListener(container, instance);
        TargetedEvents.Delivery delivery;
        boolean done;
        try (var code = rec.pluginCode(Step.ENABLE, id)) {
            delivery = events.start(new ProxyInitializeEvent(), handlers, container);
            done = delivery.await(env.timeouts().init());
        }
        if (!done) {
            stillInitialising(id, env.timeouts().init());
            return Optional.of(delivery);
        }
        var failure = delivery.failure();
        if (failure.isPresent()) throw new LoadFailure(Step.ENABLE, PlainCause.text(failure.get()), failure.get());
        return Optional.empty();
    }

    /** The init goes on in the background; its end comes back to the engine thread. What waits for it holds no plugin. */
    private void later(PluginContainer container, PluginId id, TargetedEvents.Delivery delivery) {
        var weak = new WeakReference<>(container);
        delivery.end().whenComplete((event, thrown) -> {
            try {
                env.tasks().main(() -> finishLate(weak, id, delivery));
            } catch (IllegalStateException closing) {
                env.note(id, MessageKey.ERROR_STOPPING);
            }
        });
    }

    /** The init of a slow plugin is over: as at start its listeners go live whether it failed or not. */
    private void finishLate(WeakReference<PluginContainer> weak, PluginId id, TargetedEvents.Delivery delivery) {
        var container = weak.get();
        if (container == null || !guards.initialising(container)) return;
        var log = new CleanLog(env.text());
        delivery.failure().ifPresent(failure -> log.residue(MessageKey.RESIDUE_PLUGIN_ERROR, "ProxyInitializeEvent", PlainCause.text(failure)));
        log.guard(MessageKey.CLEAN_LISTENERS, () -> goLive(container, id, () -> {
        }, NoRecorder.INSTANCE, log));
        guards.initialised(container, log);
        env.note(id, log);
    }

    /**
     * The main instance listens to everything, and the plugin gets what the proxy told the others at start. When the proxy
     * began to stop meanwhile, the plugin also gets the shutdown events that were fired before it could hear them.
     */
    private void goLive(PluginContainer container, PluginId id, Runnable live, StepRecorder rec, CleanLog log) {
        var phase = env.phase().get();
        env.internals().events().registerInternally(env.server().getEventManager(), container, container.getInstance().orElseThrow());
        live.run();
        try (var code = rec.pluginCode(Step.ENABLE, id)) {
            permissions.deliverToAll(container, id, log);
            tellBound(container, log);
        }
        if (phase == ProxyPhase.RUNNING) return;
        var missed = Teardown.Lifecycle.of(events, container);
        teardown.tell(phase == ProxyPhase.SHUTDOWN ? missed : missed.preShutdownOnly(), container, Step.ENABLE, id, rec, log);
    }

    private void tellBound(PluginContainer container, CleanLog log) {
        log.guard(MessageKey.CLEAN_LISTENERS, () -> {
            var handlers = events.handlers(ListenerBoundEvent.class, container);
            if (handlers.length == 0) return;
            for (var bound : env.endpoints().get()) {
                var delivery = events.start(bound, handlers, container);
                if (!delivery.await(env.timeouts().redeliver())) {
                    log.residue(MessageKey.RESIDUE_LIFECYCLE_TIMEOUT, "ListenerBoundEvent", String.valueOf(env.timeouts().redeliver().toSeconds()));
                }
                delivery.failure().ifPresent(failure -> log.residue(MessageKey.RESIDUE_PLUGIN_ERROR, "ListenerBoundEvent", PlainCause.text(failure)));
            }
        });
    }

    private void stillInitialising(PluginId id, Duration waited) {
        env.note(id, MessageKey.ENGINE_PROXY_STILL_INITIALISING, String.valueOf(waited.toSeconds()));
    }

    private EngineException failed(LoadAttempt attempt, PluginId id, boolean force, Throwable thrown, StepRecorder rec) {
        var failure = thrown instanceof LoadFailure known ? known : new LoadFailure(attempt.step, PlainCause.text(thrown), PlainCause.of(thrown));
        var log = new CleanLog(env.text());
        var loader = new WeakReference<ClassLoader>(attempt.loader());
        var target = new CleanTarget[1];
        log.guard(MessageKey.CLEAN_PLUGIN_LIST, () -> target[0] = attempt.targetAfterFailure(plugins));
        if (target[0] == null) {
            stopPool(attempt.container, log);
            Teardown.close(attempt.loader(), attempt.prepared.jar().getFileName().toString(), log);
        } else {
            var lifecycle = new Teardown.Lifecycle[] {attempt.lifecycle};
            if (lifecycle[0] != Teardown.Lifecycle.NONE) {
                log.guard(MessageKey.CLEAN_LISTENERS, () -> {
                    var now = Teardown.Lifecycle.of(events, attempt.container);
                    lifecycle[0] = attempt.live ? now : attempt.lifecycle.and(now);
                });
            }
            attempt.guard.rollback(target[0], log);
            teardown.run(target[0], Teardown.Mode.failedLoad(force, lifecycle[0]), rec, log);
            attempt.guard.rollback(target[0], log);
        }
        if (attempt.guard != null) guards.close(attempt.guard);
        log.counts().forEach(count -> rec.clean(count.what(), count.count()));
        var ticket = new UnloadTicket(id, attempt.prepared.descriptor().version(), attempt.prepared.jar(), List.of(loader), List.of(), List.of());
        return new EngineException(failure.step(), id, Left.REMOVED, Optional.of(ticket), log.residues(), failure.getMessage(), failure.getCause());
    }

    private void stopPool(PluginContainer container, CleanLog log) {
        if (container == null) return;
        log.guard(MessageKey.CLEAN_EXECUTORS, () -> {
            var pool = plugins.service(container);
            if (pool != null) pool.shutdown();
        });
    }
}
