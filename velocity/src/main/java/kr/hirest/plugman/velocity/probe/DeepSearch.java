package kr.hirest.plugman.velocity.probe;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The deep leak probe of the proxy, each run on a thread of its own at the lowest priority, which dies with it. The thread
 * holds the old loaders strongly for as long as it works and not a moment longer; cancelling the future stops it at the next
 * chunk. A failure completes the future exceptionally. Three parts, one after the other, sharing the time limit: the plugins
 * that use a class of the old one, the stacks of the live platform threads, and the walk over the object graph
 * ({@link GraphWalk}). No class is initialised, no code of a plugin is called, nothing is changed.
 */
public final class DeepSearch {
    static final String THREAD_NAME = "PlugManX-leak-walk";

    private final ProxyView view;
    private final WalkSettings settings;
    private final LongSupplier nanos;
    private final LoadedClasses loaded;

    DeepSearch(ProxyView view, WalkSettings settings, LongSupplier nanos, LoadedClasses loaded) {
        this.view = Objects.requireNonNull(view, "view");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.nanos = Objects.requireNonNull(nanos, "nanos");
        this.loaded = Objects.requireNonNull(loaded, "loaded");
    }

    /** The probe of the running proxy. */
    public static DeepSearch of(ProxyServer server, VelocityInternals internals) {
        var plugins = internals.plugins();
        return new DeepSearch(new LiveProxyView(server, plugins), WalkSettings.standard(), System::nanoTime,
            (loader, name) -> plugins.isPluginLoader(loader) ? plugins.findLoadedClass(loader, name) : null);
    }

    public CompletableFuture<List<Holder>> look(UnloadTicket ticket, Duration limit) {
        var future = new CompletableFuture<List<Holder>>();
        var limited = settings.withMaxTime(limit);
        var thread = Thread.ofPlatform().name(THREAD_NAME).daemon().priority(Thread.MIN_PRIORITY).inheritInheritableThreadLocals(false)
            .unstarted(() -> work(ticket, limited, future));
        thread.setContextClassLoader(DeepSearch.class.getClassLoader());
        future.whenComplete((holders, failure) -> {
            if (future.isCancelled()) thread.interrupt();
        });
        thread.start();
        return future;
    }

    private void work(UnloadTicket ticket, WalkSettings limited, CompletableFuture<List<Holder>> future) {
        try {
            var owned = LoaderSet.of(ticket);
            if (owned.isEmpty()) {
                future.complete(List.of());
                return;
            }
            var begin = nanos.getAsLong();
            var maxNanos = limited.maxTime().toNanos();
            BooleanSupplier timeUp = () -> nanos.getAsLong() - begin >= maxNanos;
            var found = new ArrayList<>(byNames(ticket, owned, limited, future::isCancelled, timeUp));
            var rest = Duration.ofNanos(Math.max(0, maxNanos - (nanos.getAsLong() - begin)));
            var walk = new GraphWalk(owned, limited.withMaxTime(rest), future::isCancelled, nanos, new FieldGuard(loaded));
            if (!found.isEmpty()) walk.othersFound();
            found.addAll(walk.run(view.walkRoots()));
            future.complete(List.copyOf(found));
        } catch (Throwable failed) {
            future.completeExceptionally(failed);
        }
    }

    /** What the class names of the old jar show. */
    private List<Holder> byNames(UnloadTicket ticket, LoaderSet owned, WalkSettings limited, BooleanSupplier cancelled, BooleanSupplier timeUp) {
        var names = JarNames.read(ticket.jar());
        if (names.isEmpty()) {
            return List.of(HolderText.NOT_CHECKED_FAILED.holder(false, HolderText.GROUP_THREAD_STACKS.text(), HolderText.REASON_NO_CLASS_LIST.text()));
        }
        var pacer = new Pacer(limited.chunkNanos(), limited.parkNanos(), nanos, cancelled);
        var plugins = view.pluginLoaders();
        var found = new ArrayList<>(LinkedUsers.find(plugins, owned, names.get().all(), loaded, pacer, timeUp));
        var certain = !plugins.containsKey(ticket.id().name().toLowerCase(Locale.ROOT));
        found.addAll(ThreadStacks.sample(view.threads(), owned, names.get(), certain, pacer, timeUp));
        return found;
    }
}
