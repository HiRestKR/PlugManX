package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.SchedulerHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Stops the scheduler tasks of the target: first the future of each task is cancelled without interrupting (so a repeating
 * task is not run again), then a running task gets time to end, then the public {@code cancel()} runs (it interrupts a task
 * that still runs, as the proxy does when it stops), and the scheduler is scanned once more because a task enters the
 * scheduler's table a moment before its future exists. Tasks are matched by identity of {@code ScheduledTask.plugin()} with
 * the target's instance, over a copy taken under the table's monitor. Engine thread; may block up to about three seconds;
 * idempotent.
 */
public final class TaskCleaner {
    private static final long UNSET_FUTURE_MILLIS = 20;
    private static final long RUNNING_MILLIS = 2000;
    private static final long INTERRUPTED_MILLIS = 1000;
    private static final long POLL_MILLIS = 5;

    private final SchedulerHandles handles;
    private final Scheduler scheduler;

    public TaskCleaner(VelocityInternals internals, Scheduler scheduler) {
        handles = internals.schedulers();
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /** @return how many tasks were found and cancelled */
    public int clean(CleanTarget target, CleanLog log) {
        Set<ScheduledTask> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        var first = tasksOf(target, log);
        seen.addAll(first);
        stopFutures(first, log);
        awaitIdle(first, RUNNING_MILLIS, log);
        cancelAll(first, log);
        var again = tasksOf(target, log);
        seen.addAll(again);
        stopFutures(again, log);
        cancelAll(again, log);
        awaitIdle(new ArrayList<>(seen), INTERRUPTED_MILLIS, log);
        for (var task : seen) {
            var thread = handles.currentTaskThread(task);
            if (thread != null) log.residue(MessageKey.RESIDUE_ASYNC_TASK, thread.getName());
        }
        for (var task : tasksOf(target, log)) log.residue(MessageKey.RESIDUE_TASK, "status=" + task.status());
        log.count(MessageKey.CLEAN_TASKS, seen.size());
        return seen.size();
    }

    /** How many tasks of the target are still in the scheduler. */
    public int remaining(CleanTarget target) {
        return tasksOf(target).size();
    }

    private List<ScheduledTask> tasksOf(CleanTarget target) {
        var table = handles.tasksByPlugin(scheduler);
        var found = new ArrayList<ScheduledTask>();
        synchronized (table) {
            for (var task : table.values()) {
                if (task.plugin() == target.instance()) found.add(task);
            }
        }
        return found;
    }

    private List<ScheduledTask> tasksOf(CleanTarget target, CleanLog log) {
        var found = new ArrayList<ScheduledTask>();
        log.guard(MessageKey.CLEAN_TASKS, () -> found.addAll(tasksOf(target)));
        return found;
    }

    /** Cancels the futures that exist; the ones that do not exist yet get one retry after a short wait. */
    private void stopFutures(List<ScheduledTask> tasks, CleanLog log) {
        var unset = new ArrayList<ScheduledTask>();
        for (var task : tasks) {
            log.guard(MessageKey.CLEAN_TASKS, () -> {
                var future = handles.future(task);
                if (future == null) unset.add(task);
                else future.cancel(false);
            });
        }
        if (unset.isEmpty()) return;
        log.guard(MessageKey.CLEAN_TASKS, () -> Thread.sleep(UNSET_FUTURE_MILLIS));
        for (var task : unset) {
            log.guard(MessageKey.CLEAN_TASKS, () -> {
                var future = handles.future(task);
                if (future != null) future.cancel(false);
            });
        }
    }

    private void awaitIdle(List<ScheduledTask> tasks, long millis, CleanLog log) {
        var deadline = System.nanoTime() + millis * 1_000_000L;
        for (var task : tasks) {
            while (handles.currentTaskThread(task) != null && System.nanoTime() < deadline) {
                if (!log.guard(MessageKey.CLEAN_TASKS, () -> Thread.sleep(POLL_MILLIS))) return;
            }
        }
    }

    private void cancelAll(List<ScheduledTask> tasks, CleanLog log) {
        for (var task : tasks) log.guard(MessageKey.CLEAN_TASKS, task::cancel);
    }
}
