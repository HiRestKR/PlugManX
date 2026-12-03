package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.paper.check.SchedulerInternals;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Keeps the deadline list of the global scheduler that holds the engine's own task (06 A1, spike S1b). The server takes
 * that list out of its map before it runs the tasks in it, so a task of the target that is due in the same tick is no
 * longer found by {@code disablePlugin} and would still run. The engine calls {@link #capture} right after it queues
 * its main task, while the list is still in the map; {@link TaskCleaner} later cancels the target's entries through it.
 * Main thread.
 */
public final class DeadlineCapture {
    private final SchedulerInternals internals;
    private final FoliaGlobalRegionScheduler scheduler;
    private List<? extends ScheduledTask> saved = List.of();

    public DeadlineCapture(SchedulerInternals internals, FoliaGlobalRegionScheduler scheduler) {
        this.internals = Objects.requireNonNull(internals, "internals");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * Remembers the list that contains {@code queued}, found by identity.
     *
     * @return false when no list holds it (the task already ran or was cancelled); nothing is kept then
     */
    public boolean capture(ScheduledTask queued) {
        synchronized (internals.globalLock(scheduler)) {
            for (var list : internals.globalTasks(scheduler).values()) {
                for (var task : list) {
                    if (task == queued) {
                        saved = list;
                        return true;
                    }
                }
            }
        }
        saved = List.of();
        return false;
    }

    /** A copy of the saved list, taken under the scheduler's lock because the list may still be in the map. */
    List<ScheduledTask> entries() {
        synchronized (internals.globalLock(scheduler)) {
            return new ArrayList<>(saved);
        }
    }

    /** Forgets the list, so no old task stays reachable. */
    public void clear() {
        saved = List.of();
    }
}
