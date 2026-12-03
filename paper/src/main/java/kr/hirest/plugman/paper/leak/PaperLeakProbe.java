package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.link.LoadedClasses;
import kr.hirest.plugman.paper.link.ServerLoadedClasses;

import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * Looks for what keeps the class loaders of an unloaded plugin alive, and only reports. It works with the weak
 * references of the ticket: every strong reference it takes to a loader, class or object of the old plugin lives on the
 * stack of one call (of one walk thread, for {@link #deep}) and is gone when that returns, also when it throws. Holder
 * texts are {@link HolderText}s: class, field, thread and plugin names, never values.
 *
 * <p>{@link #cheap} runs on the main thread within {@link #CHEAP_BUDGET}: it checks a deadline between groups (and
 * inside long ones) and says in an uncertain holder which groups it did not reach. A group that throws becomes a
 * "not checked" holder of its own; nothing else is lost.
 *
 * <p>{@link #deep} walks the object graph on a thread of its own, see {@link GraphWalk}. Server objects that exist only
 * for a moment after an unload are not followed during the first {@value #TRANSIENT_SECONDS} seconds, counted from the
 * probe's first sight of the ticket (see {@link FirstSight}). Statics of classes that no reached instance belongs to are
 * not read: whether a class is initialised cannot be seen without initialising it, and the class lists of the plugin
 * loaders (which exist for plugin.yml plugins only, not for paper plugins) tell nothing about that.
 */
public final class PaperLeakProbe implements LeakProbe {
    /** What {@link #cheap} may use of the main thread. */
    public static final Duration CHEAP_BUDGET = Duration.ofMillis(2);
    static final long TRANSIENT_SECONDS = 60;

    private final ServerView view;
    private final LongSupplier nanos;
    private final long budgetNanos;
    private final FirstSight sights;
    private final DeepSearch search;

    public PaperLeakProbe(ServerView view) {
        this(view, System::nanoTime, CHEAP_BUDGET, InstantSource.system(), WalkSettings.standard(), FieldGuard.NOTHING);
    }

    PaperLeakProbe(ServerView view, LongSupplier nanos, Duration budget) {
        this(view, nanos, budget, InstantSource.system(), WalkSettings.standard(), FieldGuard.NOTHING);
    }

    PaperLeakProbe(ServerView view, LongSupplier nanos, Duration budget, InstantSource clock, WalkSettings settings) {
        this(view, nanos, budget, clock, settings, FieldGuard.NOTHING);
    }

    PaperLeakProbe(ServerView view, LongSupplier nanos, Duration budget, InstantSource clock, WalkSettings settings, LoadedClasses loaded) {
        this.view = view;
        this.nanos = nanos;
        this.budgetNanos = budget.toNanos();
        this.sights = new FirstSight(clock);
        this.search = new DeepSearch(view, settings, System::nanoTime, loaded);
    }

    /**
     * The probe for the running server. A thread of its own loads the probe's classes at once, so that the first
     * {@link #cheap} call on the main thread does not spend its budget on class loading; it reads no server data.
     */
    public static PaperLeakProbe create(Internals internals) {
        Preload.start((thread, failure) -> thread.getThreadGroup().uncaughtException(thread, failure));
        return new PaperLeakProbe(new LiveServerView(internals), System::nanoTime, CHEAP_BUDGET, InstantSource.system(), WalkSettings.standard(),
            new ServerLoadedClasses(internals.classLoaders(), List::of));
    }

    @Override
    public List<Holder> cheap(UnloadTicket ticket) {
        sights.age(ticket);
        var owned = LoaderSet.of(ticket);
        if (owned.isEmpty()) return List.of();
        var scan = new Scan(nanos, budgetNanos);
        GroupRun.run(CheapGroups.ALL, view, owned, scan);
        return scan.result();
    }

    @Override
    public CompletableFuture<List<Holder>> deep(UnloadTicket ticket, Duration limit) {
        var young = sights.age(ticket).compareTo(Duration.ofSeconds(TRANSIENT_SECONDS)) < 0;
        return search.start(ticket, limit, young);
    }
}
