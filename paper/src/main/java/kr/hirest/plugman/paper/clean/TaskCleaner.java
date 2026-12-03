package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.SchedulerInternals;
import kr.hirest.plugman.paper.engine.TargetRef;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Task remains after {@code disablePlugin} (design step 6, 06 A1, A14, A20): target tasks in the deadline list of the
 * running engine task are cancelled through the list saved at queue time; target entries are swept out of the global
 * scheduler's table and out of the entity schedulers, including the entries that are running right now.
 * {@link #sweepGlobal} repeats the table sweep at finish and one tick later. Main thread.
 *
 * <p>The global part and the entity part always both run, whatever either throws; the first failure is rethrown after.
 */
public final class TaskCleaner implements CleanStep {
    private final GlobalTasks global;
    private final EntityTasks entities;
    private final Supplier<? extends Collection<? extends EntityScheduler>> schedulers;

    /**
     * @param schedulers the entity schedulers to visit: the server's tick list, plus the schedulers of entities that
     *                   are not in it where the caller can reach them (players)
     */
    public TaskCleaner(SchedulerInternals internals, FoliaGlobalRegionScheduler scheduler, DeadlineCapture deadline,
                       Supplier<? extends Collection<? extends EntityScheduler>> schedulers) {
        this(internals, scheduler, deadline, schedulers, EntityTasks::isServerWrapper);
    }

    TaskCleaner(SchedulerInternals internals, FoliaGlobalRegionScheduler scheduler, DeadlineCapture deadline,
                Supplier<? extends Collection<? extends EntityScheduler>> schedulers, java.util.function.Predicate<Class<?>> serverWrapper) {
        Objects.requireNonNull(internals, "internals");
        global = new GlobalTasks(internals, Objects.requireNonNull(scheduler, "scheduler"), Objects.requireNonNull(deadline, "deadline"));
        entities = new EntityTasks(internals, serverWrapper);
        this.schedulers = Objects.requireNonNull(schedulers, "schedulers");
    }

    @Override
    public String name() {
        return "tasks";
    }

    @Override
    public void run(CleanRun run) {
        var failures = new Failures();
        failures.attempt(() -> {
            run.count(MessageKey.CLEAN_GLOBAL_TASKS, global.cancelInSavedList(run.target()));
            run.count(MessageKey.CLEAN_GLOBAL_TASKS, global.sweep(run.target()));
        });
        failures.attempt(() -> entities.clean(run.target(), schedulers.get(), run, failures));
        failures.rethrow();
    }

    /** Every entity scheduler that has tasks right now, from the server's tick list; the base of the supplier. Needs a running server. */
    public static List<EntityScheduler> tickList() {
        return EntityTasks.tickList();
    }

    /** Sweeps the global table again, for the engine's finish and the tick after it. */
    public int sweepGlobal(TargetRef target) {
        return global.sweep(target);
    }
}
