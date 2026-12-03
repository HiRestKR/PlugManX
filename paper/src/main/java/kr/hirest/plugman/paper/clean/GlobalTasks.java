package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.paper.check.SchedulerInternals;
import kr.hirest.plugman.paper.engine.TargetRef;

/**
 * Entries of the global region scheduler that belong to a target. Cancelling is by the task's own owner, which is the
 * plugin object, never by name. Both methods can run again: a cancelled or removed entry is not counted twice.
 */
final class GlobalTasks {
    private final SchedulerInternals internals;
    private final FoliaGlobalRegionScheduler scheduler;
    private final DeadlineCapture deadline;

    GlobalTasks(SchedulerInternals internals, FoliaGlobalRegionScheduler scheduler, DeadlineCapture deadline) {
        this.internals = internals;
        this.scheduler = scheduler;
        this.deadline = deadline;
    }

    /**
     * Cancels the target's tasks in the saved deadline list. They are cancelled, not removed: the server walks that
     * list by index while this runs.
     *
     * @return how many were cancelled now
     */
    int cancelInSavedList(TargetRef target) {
        var cancelled = 0;
        for (var task : deadline.entries()) {
            if (!target.owns(task.getOwningPlugin())) continue;
            if (cancelledNow(task.cancel())) cancelled++;
        }
        return cancelled;
    }

    /**
     * Removes the target's tasks from the scheduler's table, which still holds cancelled ones and with them the plugin
     * and its loader.
     *
     * @return how many entries were removed
     */
    int sweep(TargetRef target) {
        var removed = 0;
        synchronized (internals.globalLock(scheduler)) {
            var lists = internals.globalTasks(scheduler).values().iterator();
            while (lists.hasNext()) {
                var list = lists.next();
                var before = list.size();
                list.removeIf(task -> {
                    if (!target.owns(task.getOwningPlugin())) return false;
                    task.cancel();
                    return true;
                });
                removed += before - list.size();
                if (list.isEmpty()) lists.remove();
            }
        }
        return removed;
    }

    private static boolean cancelledNow(ScheduledTask.CancelledState state) {
        return state == ScheduledTask.CancelledState.CANCELLED_BY_CALLER
            || state == ScheduledTask.CancelledState.NEXT_RUNS_CANCELLED;
    }
}
