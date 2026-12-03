package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Retires the executor of the target. Inside {@code synchronized (container)}, the monitor the proxy takes to create the
 * executor, the container's executor is replaced by {@link #proxyPool()}: a wrapper of its own around the pool of the virtual
 * {@code velocity} plugin whose {@code shutdown} does not reach that pool, so a late {@code shutdown()} of the dead plugin
 * cannot end the proxy's shared pool. A later read never creates a new pool; a reference that was read before the swap is the
 * old pool and is rejected after its {@code shutdown()}, which is intended. The old pool gets {@code shutdown()} and a bounded
 * wait, never {@code shutdownNow()}: it may be running event chains of other plugins. The old executor is read from the
 * field, not from {@code getExecutorService()} (which would create one), and a container that already has a wrapper is left
 * alone, so a second call changes nothing. The old pool is kept (strongly, because its worker threads reference only the
 * pool inside the wrapper that the container handed out) until the verifier has asked whether it ended. Engine thread; blocks
 * up to the wait.
 */
public final class ExecutorRetirer {
    private static final Duration TERMINATION = Duration.ofSeconds(10);
    private static final String VIRTUAL = "velocity";

    private record Retired(WeakReference<PluginContainer> container, ExecutorService pool, AtomicBoolean reported) {
    }

    private final PluginHandles plugins;
    private final PluginManager manager;
    private final Duration termination;
    private final List<Retired> retired = new CopyOnWriteArrayList<>();

    public ExecutorRetirer(VelocityInternals internals, PluginManager manager) {
        this(internals, manager, TERMINATION);
    }

    public ExecutorRetirer(VelocityInternals internals, PluginManager manager, Duration termination) {
        plugins = internals.plugins();
        this.manager = Objects.requireNonNull(manager, "manager");
        this.termination = Objects.requireNonNull(termination, "termination");
    }

    /** @return whether the old pool, if there was one, has ended */
    public boolean retire(CleanTarget target, CleanLog log) {
        var swapped = new ExecutorService[1];
        var container = target.container();
        if (!log.guard(MessageKey.CLEAN_EXECUTORS, () -> {
            var replacement = proxyPool();
            synchronized (container) {
                swapped[0] = plugins.service(container);
                if (!(swapped[0] instanceof ProxyPool)) plugins.replaceService(container, replacement);
            }
        })) return false;
        var old = swapped[0];
        if (old == null || old instanceof ProxyPool) return true;
        var entry = new Retired(new WeakReference<>(container), old, new AtomicBoolean());
        retired.removeIf(other -> other.container().get() == null);
        retired.add(entry);
        log.count(MessageKey.CLEAN_EXECUTORS, 1);
        var ended = new boolean[1];
        log.guard(MessageKey.CLEAN_EXECUTORS, () -> {
            old.shutdown();
            ended[0] = old.awaitTermination(termination.toMillis(), TimeUnit.MILLISECONDS);
        });
        if (!ended[0]) {
            entry.reported().set(true);
            log.residue(MessageKey.RESIDUE_EXECUTOR, threadNames(target));
        }
        return ended[0];
    }

    /**
     * A new wrapper around the proxy's own pool, for one container: it runs work on that pool but a shutdown of it reaches only
     * the wrapper, which then reports itself as shut down and terminated at once (the proxy's own stop calls
     * {@code shutdown()} and {@code awaitTermination(10 s)} on the pool of every registered container). Each dead container
     * gets its own, so one dead plugin's {@code shutdown()} does not show in the others.
     */
    public ExecutorService proxyPool() {
        var virtual = manager.getPlugin(VIRTUAL).orElseThrow(() -> new IllegalStateException("the virtual plugin " + VIRTUAL + " is not registered"))
            .getExecutorService();
        return new ProxyPool(virtual);
    }

    /** Gives a container that has no running plugin any more (a plugin that stays listed as disabled) a wrapper of the proxy's pool. */
    public void useProxyPool(PluginContainer container) {
        var replacement = proxyPool();
        synchronized (container) {
            if (!(plugins.service(container) instanceof ProxyPool)) plugins.replaceService(container, replacement);
        }
    }

    /** The pool that {@link #retire} of this target took away, until the verifier has asked about it. */
    public Optional<ExecutorService> retiredPool(CleanTarget target) {
        for (var entry : retired) {
            if (entry.container().get() == target.container()) return Optional.of(entry.pool());
        }
        return Optional.empty();
    }

    /**
     * Asks the pool that {@link #retire} took away whether it has ended, for at most {@code wait}, and forgets it. A pool that
     * has not ended gets a residue unless {@code retire} wrote one already.
     *
     * @return whether the pool is still running
     */
    boolean stillRunning(CleanTarget target, Duration wait, CleanLog log) throws InterruptedException {
        for (var entry : retired) {
            if (entry.container().get() != target.container()) continue;
            retired.remove(entry);
            if (entry.pool().awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS)) return false;
            if (!entry.reported().get()) log.residue(MessageKey.RESIDUE_EXECUTOR, threadNames(target));
            return true;
        }
        return false;
    }

    /** Whether the container still holds a pool of its own, that is one other than a wrapper of the proxy's. */
    public boolean holdsOwnPool(CleanTarget target) {
        var current = plugins.service(target.container());
        return current != null && !(current instanceof ProxyPool);
    }

    /** The names of the pool's live threads, or the name they would have; for a residue. */
    private static String threadNames(CleanTarget target) {
        var prefix = target.container().getDescription().getName().orElse(target.id()) + " - Task Executor";
        var names = new ArrayList<String>();
        for (var thread : Threads.all()) {
            if (thread.isAlive() && thread.getName().startsWith(prefix)) names.add(thread.getName());
        }
        return names.isEmpty() ? prefix : String.join(", ", names);
    }
}
