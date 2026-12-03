package kr.hirest.plugman.velocity.internals;

import com.google.common.collect.Multimap;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;

import java.lang.invoke.VarHandle;
import java.util.concurrent.ScheduledFuture;

/**
 * The proxy scheduler: its tasks by plugin and the two fields of a task that tell whether it runs. A task is a
 * {@link ScheduledTask} whose class is not public. Thread: the engine thread; the multimap is the proxy's own and
 * synchronised by the scheduler, so it is read through a copy.
 */
public final class SchedulerHandles {
    private static final String SCHEDULER = Handles.P + "scheduler.VelocityScheduler";
    private static final String TASK = SCHEDULER + "$VelocityTask";

    private final VarHandle byPlugin;
    private final VarHandle future;
    private final VarHandle thread;

    SchedulerHandles(Handles h) {
        byPlugin = h.field(SCHEDULER, "tasksByPlugin", true);
        future = h.field(TASK, "future", true);
        thread = h.field(TASK, "currentTaskThread", true);
    }

    /** Live tasks by plugin object or container. Copy under its monitor; never iterate it directly. */
    @SuppressWarnings("unchecked")
    public Multimap<Object, ScheduledTask> tasksByPlugin(Scheduler scheduler) {
        return (Multimap<Object, ScheduledTask>) byPlugin.get(scheduler);
    }

    /** The future of a task; null until the task is scheduled, because the task enters the multimap first. */
    public ScheduledFuture<?> future(ScheduledTask task) {
        return (ScheduledFuture<?>) future.get(task);
    }

    /** The thread that runs the task right now, or null. */
    public Thread currentTaskThread(ScheduledTask task) {
        return (Thread) thread.get(task);
    }
}
