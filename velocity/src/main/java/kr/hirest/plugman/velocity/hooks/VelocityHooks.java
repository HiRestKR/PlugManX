package kr.hirest.plugman.velocity.hooks;

import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.Hooks;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.api.PlugManPostOperationEvent;
import kr.hirest.plugman.velocity.api.PlugManPreOperationEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Calls into the public API of PlugManX: the state keepers and the two operation events. Engine thread, which waits for
 * foreign code with a bound and never runs it itself: a keeper runs on the executor of its plugin, the events start on an
 * async thread, so a handler that never returns holds neither. A keeper that throws or takes too long ends
 * {@link #collectState} with an exception of PlugManX's own: core logs it with the plugin name and drops what that keeper
 * wrote. The proxy has no gentle unload. Nothing is kept between calls.
 */
public final class VelocityHooks implements Hooks {
    /** How long foreign code may take. */
    public static final Duration LIMIT = Duration.ofSeconds(5);

    private final PluginManager plugins;
    private final EventManager events;
    private final Tasks tasks;
    private final Function<Reason, String> text;
    private final Duration limit;

    public VelocityHooks(PluginManager plugins, EventManager events, Tasks tasks, Function<Reason, String> text, Duration limit) {
        this.plugins = Objects.requireNonNull(plugins, "plugins");
        this.events = Objects.requireNonNull(events, "events");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.text = Objects.requireNonNull(text, "text");
        this.limit = Objects.requireNonNull(limit, "limit");
    }

    @Override
    public Optional<Reason> askUnload(PluginId id) {
        return Optional.empty();
    }

    @Override
    public void before(Op op, List<PluginId> ids, OpOptions o) {
        fire(new PlugManPreOperationEvent(name(op), names(ids), o.data(), o.force()));
    }

    @Override
    public void collectState(PluginId id, StateVault.Writer w) {
        var container = plugins.getPlugin(id.name()).orElse(null);
        if (container == null || container.getInstance().isEmpty()) return;
        var keeper = PlugManBridge.stateKeeper(container.getInstance().get().getClass().getClassLoader()).orElse(null);
        if (keeper == null) return;
        var out = new StateOut(w);
        try {
            var end = new CompletableFuture<Void>();
            run(container, () -> {
                try {
                    keeper.saveState(out);
                    end.complete(null);
                } catch (Throwable thrown) {
                    end.completeExceptionally(new IllegalStateException(describe(thrown)));
                }
            });
            await(end, "StateKeeper");
        } finally {
            out.close();
        }
    }

    @Override
    public void after(Result r) {
        try {
            var failure = r.failures().isEmpty() ? null : r.failures().getFirst();
            var plugin = failure == null || failure.id().equals(PluginId.OPERATION) ? null : failure.id().name();
            var step = failure == null ? null : failure.step().name().toLowerCase(Locale.ROOT);
            fire(new PlugManPostOperationEvent(name(r.op()), names(List.copyOf(r.outcomes().keySet())), r.success(), r.rolledBack(), plugin, step));
        } finally {
            var alive = new ArrayList<ClassLoader>();
            for (var container : plugins.getPlugins()) container.getInstance().ifPresent(instance -> alive.add(instance.getClass().getClassLoader()));
            PlugManBridge.retainOnly(alive);
        }
    }

    /** The proxy logs what a listener throws and goes on with the next one. */
    private void fire(Object event) {
        var end = new CompletableFuture<Void>();
        tasks.async(() -> {
            try {
                events.fire(event).whenComplete((done, thrown) -> {
                    if (thrown == null) end.complete(null);
                    else end.completeExceptionally(new IllegalStateException(describe(thrown)));
                });
            } catch (Throwable thrown) {
                end.completeExceptionally(new IllegalStateException(describe(thrown)));
            }
        });
        await(end, event.getClass().getSimpleName());
    }

    private void await(CompletableFuture<Void> end, String what) {
        try {
            end.get(limit.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException late) {
            throw new IllegalStateException(text.apply(Reason.of(MessageKey.RESIDUE_LIFECYCLE_TIMEOUT, what, String.valueOf(limit.toSeconds()))));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw (IllegalStateException) e.getCause();
        }
    }

    private void run(PluginContainer container, Runnable job) {
        try {
            container.getExecutorService().execute(job);
        } catch (RejectedExecutionException closedByThePlugin) {
            tasks.async(job);
        }
    }

    /** Text only: an exception of a plugin refers to its classes. */
    private static String describe(Throwable thrown) {
        try {
            return thrown.toString();
        } catch (RuntimeException | LinkageError unreadable) {
            return thrown.getClass().getName();
        }
    }

    private static String name(Op op) {
        return op.name().toLowerCase(Locale.ROOT);
    }

    private static List<String> names(List<PluginId> ids) {
        return ids.stream().map(PluginId::name).toList();
    }
}
