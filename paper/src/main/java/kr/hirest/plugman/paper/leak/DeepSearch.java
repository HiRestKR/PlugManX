package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.paper.link.LoadedClasses;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Runs the deep probe, each on a thread of its own at the lowest priority, which dies with the probe. The thread holds the
 * loaders strongly for as long as it works and not a moment longer; cancelling the future stops it at the next chunk. A
 * failure completes the future exceptionally. Three parts, one after the other, sharing the time limit:
 * <ol>
 *   <li>the groups that moved here from the cheap probe ({@link CheapGroups#ASYNC});</li>
 *   <li>the stacks of the live platform threads, for code of the old plugin on a plain {@code Thread};</li>
 *   <li>the walk over the object graph, {@link GraphWalk}.</li>
 * </ol>
 */
final class DeepSearch {
    static final String THREAD_NAME = "PlugManX-leak-walk";

    private final ServerView view;
    private final WalkSettings settings;
    private final LongSupplier nanos;
    private final LoadedClasses loaded;

    DeepSearch(ServerView view, WalkSettings settings, LongSupplier nanos, LoadedClasses loaded) {
        this.view = view;
        this.settings = settings;
        this.nanos = nanos;
        this.loaded = loaded;
    }

    CompletableFuture<List<Holder>> start(UnloadTicket ticket, Duration limit, boolean hideTransients) {
        var future = new CompletableFuture<List<Holder>>();
        var limited = settings.withMaxTime(limit);
        var walkSettings = hideTransients ? limited : limited.withTransients(Set.of());
        var thread = Thread.ofPlatform().name(THREAD_NAME).daemon().priority(Thread.MIN_PRIORITY).inheritInheritableThreadLocals(false)
            .unstarted(() -> work(ticket, walkSettings, future));
        thread.setContextClassLoader(DeepSearch.class.getClassLoader());
        future.whenComplete((holders, failure) -> {
            if (future.isCancelled()) thread.interrupt();
        });
        thread.start();
        return future;
    }

    private void work(UnloadTicket ticket, WalkSettings walkSettings, CompletableFuture<List<Holder>> future) {
        try {
            var owned = LoaderSet.of(ticket);
            if (owned.isEmpty()) {
                future.complete(List.of());
                return;
            }
            var begin = nanos.getAsLong();
            var maxNanos = walkSettings.maxTime().toNanos();
            BooleanSupplier timeUp = () -> nanos.getAsLong() - begin >= maxNanos;
            var found = new ArrayList<Holder>();
            var checks = new Scan(nanos, Long.MAX_VALUE);
            GroupRun.run(CheapGroups.ASYNC, view, owned, checks);
            found.addAll(checks.result());
            if (!future.isCancelled()) found.addAll(stacks(ticket, owned, walkSettings, future::isCancelled, timeUp));
            var rest = Duration.ofNanos(Math.max(0, maxNanos - (nanos.getAsLong() - begin)));
            var walk = new GraphWalk(owned, walkSettings.withMaxTime(rest), future::isCancelled, nanos, new FieldGuard(loaded));
            if (!found.isEmpty()) walk.othersFound();
            found.addAll(walk.run(view.walkRoots()));
            future.complete(List.copyOf(found));
        } catch (Throwable failed) {
            future.completeExceptionally(failed);
        }
    }

    private List<Holder> stacks(UnloadTicket ticket, LoaderSet owned, WalkSettings walkSettings, BooleanSupplier cancelled, BooleanSupplier timeUp) {
        var names = JarNames.read(ticket.jar());
        if (names.isEmpty()) {
            return List.of(HolderText.NOT_CHECKED_FAILED.holder(false, HolderText.GROUP_THREAD_STACKS.text(), HolderText.REASON_NO_CLASS_LIST.text()));
        }
        var pacer = new Pacer(walkSettings.chunkNanos(), walkSettings.parkNanos(), nanos, cancelled);
        return ThreadStacks.sample(view.threads(), owned, names.get(), !loadedNow(ticket), pacer, timeUp);
    }

    /** True when a plugin of the ticket's name is loaded, so that a thread may run the code of a new instance; also when that cannot be told. */
    private boolean loadedNow(UnloadTicket ticket) {
        try {
            return view.loadedPluginNames().contains(ticket.id().name().toLowerCase(Locale.ROOT));
        } catch (RuntimeException unknown) {
            return true;
        }
    }
}
