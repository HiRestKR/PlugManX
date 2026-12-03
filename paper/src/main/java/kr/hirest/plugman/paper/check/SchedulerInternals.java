package kr.hirest.plugman.paper.check;

import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaAsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.craftbukkit.scheduler.CraftTask;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Task queues of the global and the entity schedulers, which the server keeps private. Read and change them only while
 * holding the matching lock. Required, except {@link #currentlyExecuting}: without it the running entity tasks are
 * counted as residue.
 */
public final class SchedulerInternals {
    private static final String ENTITY = "io.papermc.paper.threadedregions.EntityScheduler";

    private final VarHandle globalLock;
    private final VarHandle globalTasks;
    private final VarHandle entityLock;
    private final VarHandle entityTasks;
    private final VarHandle executing;
    private final VarHandle asyncTasks;
    private final VarHandle asyncHalf;
    private final MethodHandle newTask;
    private final MethodHandle addTask;
    private final MethodHandle taskRun;
    private final MethodHandle taskRetired;

    SchedulerInternals(Handles h) {
        globalLock = h.field(FoliaGlobalRegionScheduler.class, "stateLock", true);
        globalTasks = h.field(FoliaGlobalRegionScheduler.class, "tasksByDeadline", true);
        entityLock = h.field(EntityScheduler.class, "stateLock", true);
        entityTasks = h.field(EntityScheduler.class, "oneTimeDelayed", true);
        executing = h.field(ENTITY, "currentlyExecuting", false);
        asyncTasks = h.field(FoliaAsyncScheduler.class, "tasks", false);
        asyncHalf = h.field(CraftScheduler.class, "asyncScheduler", false);
        newTask = h.constructor(CraftTask.class, false, Object.class);
        addTask = h.method(CraftScheduler.class, "addTask", false, CraftTask.class);
        var task = Handles.named(ENTITY + "$ScheduledTask");
        taskRun = h.method(task, "run", true);
        taskRetired = h.method(task, "retired", true);
    }

    /** The monitor that guards {@link #globalTasks}. */
    public Object globalLock(FoliaGlobalRegionScheduler scheduler) {
        return (Object) globalLock.get(scheduler);
    }

    /** Deadline tick to the tasks due then. Only while holding {@link #globalLock}. */
    @SuppressWarnings("unchecked")
    public Long2ObjectOpenHashMap<List<? extends ScheduledTask>> globalTasks(FoliaGlobalRegionScheduler scheduler) {
        return (Long2ObjectOpenHashMap<List<? extends ScheduledTask>>) globalTasks.get(scheduler);
    }

    /** The monitor that guards {@link #entityTasks}. */
    public Object entityLock(EntityScheduler scheduler) {
        return (Object) entityLock.get(scheduler);
    }

    /**
     * Deadline tick to the queued entity tasks, whose class is private to the server; ask {@link #taskRun} and
     * {@link #taskRetired} for what they hold. Only while holding {@link #entityLock}.
     */
    @SuppressWarnings("unchecked")
    public Long2ObjectOpenHashMap<List<Object>> entityTasks(EntityScheduler scheduler) {
        return (Long2ObjectOpenHashMap<List<Object>>) entityTasks.get(scheduler);
    }

    /**
     * Optional: tasks being executed right now.
     *
     * @throws MissingInternalException when this server has no such queue
     */
    @SuppressWarnings("unchecked")
    public ArrayDeque<Object> currentlyExecuting(EntityScheduler scheduler) {
        return (ArrayDeque<Object>) Handles.need(executing, ENTITY + "#currentlyExecuting").get(scheduler);
    }

    /**
     * Optional: the tasks of the async scheduler, running or not, as the server's own set. Shows which async tasks
     * still execute.
     *
     * @throws MissingInternalException when this server has no such set
     */
    @SuppressWarnings("unchecked")
    public Set<? extends ScheduledTask> asyncTasks(FoliaAsyncScheduler scheduler) {
        return (Set<? extends ScheduledTask>) Handles.need(asyncTasks, FoliaAsyncScheduler.class.getName() + "#tasks").get(scheduler);
    }

    /**
     * Optional: the part of the Bukkit scheduler that keeps the tasks off the main thread. Any thread.
     *
     * @throws MissingInternalException when this server has no such part
     */
    public CraftScheduler asyncHalf(CraftScheduler scheduler) {
        return (CraftScheduler) Handles.need(asyncHalf, CraftScheduler.class.getName() + "#asyncScheduler").get(scheduler);
    }

    /**
     * Optional: puts a task of the server itself, without plugin and id, at the end of the scheduler's queue, as the
     * server does for its own housekeeping. It runs once when the queue is next read and is not kept as a task. Any thread.
     *
     * @throws MissingInternalException when this server queues differently
     */
    public void queueSystemTask(CraftScheduler scheduler, Runnable work) {
        var make = Handles.need(newTask, CraftTask.class.getName() + "#<init>");
        var add = Handles.need(addTask, CraftScheduler.class.getName() + "#addTask");
        try {
            add.invoke(scheduler, (CraftTask) make.invoke((Object) work));
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    /** The run callback of an entry of {@link #entityTasks}; its lambda class names the owning plugin. */
    public Consumer<?> taskRun(Object entry) {
        try {
            return (Consumer<?>) taskRun.invoke(entry);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    /** The retired callback of an entry of {@link #entityTasks}. */
    public Consumer<?> taskRetired(Object entry) {
        try {
            return (Consumer<?>) taskRetired.invoke(entry);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }
}
