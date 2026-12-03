package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.engine.TargetRef;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitWorker;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Is any code of the old instance still running (contract K10, K12)? Looks at target-owned async scheduler tasks that
 * execute, Bukkit workers with a target owner (inspecting Bukkit tasks is allowed here, 06 A28), and live threads whose
 * class was defined by the target's loaders or whose context class loader is one of them. A thread's Runnable cannot
 * be read, so a pool thread running target code is seen only through its context loader. The check keeps nothing: the
 * engine holds a {@link Snapshot} between ticks, which refers to the plugin and the loaders weakly, so waiting for the
 * old instance never keeps its loader alive. Main thread.
 */
public final class QuietCheck {
    /** The loaders and the plugin of a target, weakly, plus its meta (plain data). */
    public static final class Snapshot {
        private final PluginMeta meta;
        private final WeakReference<Plugin> plugin;
        private final List<WeakReference<ClassLoader>> loaders = new ArrayList<>();

        public Snapshot(TargetRef target) {
            meta = target.meta();
            plugin = new WeakReference<>(target.plugin());
            for (var loader : target.loaders()) loaders.add(new WeakReference<>(loader));
        }

        /** The target as far as it is still alive; null when its loaders are all collected, which means quiet. */
        TargetRef live() {
            var alive = new ArrayList<ClassLoader>();
            for (var ref : loaders) {
                var loader = ref.get();
                if (loader != null) alive.add(loader);
            }
            return alive.isEmpty() ? null : new TargetRef(meta, plugin.get(), alive);
        }
    }

    private final Supplier<? extends Collection<? extends ScheduledTask>> asyncTasks;
    private final Supplier<? extends Collection<? extends BukkitWorker>> workers;
    private final Supplier<? extends Collection<? extends Thread>> threads;

    /**
     * @param asyncTasks the async scheduler's tasks, see {@code SchedulerInternals.asyncTasks}
     * @param workers    {@code BukkitScheduler.getActiveWorkers()}
     * @param threads    live threads, see {@link #liveThreads()}
     */
    public QuietCheck(Supplier<? extends Collection<? extends ScheduledTask>> asyncTasks,
                      Supplier<? extends Collection<? extends BukkitWorker>> workers,
                      Supplier<? extends Collection<? extends Thread>> threads) {
        this.asyncTasks = Objects.requireNonNull(asyncTasks, "asyncTasks");
        this.workers = Objects.requireNonNull(workers, "workers");
        this.threads = Objects.requireNonNull(threads, "threads");
    }

    /** The active workers of the running server's Bukkit scheduler. */
    public static List<BukkitWorker> activeWorkers() {
        return Bukkit.getScheduler().getActiveWorkers();
    }

    /** Every live platform thread, found through the thread groups; no stack is read. */
    public static List<Thread> liveThreads() {
        var root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) root = root.getParent();
        var all = new Thread[root.activeCount() + 16];
        var n = root.enumerate(all, true);
        return List.of(java.util.Arrays.copyOf(all, n));
    }

    public Snapshot snapshot(TargetRef target) {
        return new Snapshot(target);
    }

    /** True when nothing of the target still executes. */
    public boolean quiet(Snapshot snapshot) {
        var target = snapshot.live();
        return target == null || busy(target).isEmpty();
    }

    /** True when nothing of the target still executes. */
    public boolean quiet(TargetRef target) {
        return busy(target).isEmpty();
    }

    /** What still executes, as residues for the line "not quiet after N seconds". */
    public List<Reason> busy(TargetRef target) {
        var out = new ArrayList<Reason>();
        for (var task : asyncTasks.get()) {
            if (!target.owns(task.getOwningPlugin())) continue;
            var state = task.getExecutionState();
            if (state == ScheduledTask.ExecutionState.RUNNING || state == ScheduledTask.ExecutionState.CANCELLED_RUNNING) {
                out.add(Reason.of(MessageKey.RESIDUE_ASYNC_TASK, "스케줄러 작업 (" + target.name() + ")"));
            }
        }
        for (var worker : workers.get()) {
            if (target.owns(worker.getOwner())) out.add(Reason.of(MessageKey.RESIDUE_ASYNC_TASK, "Bukkit 작업 " + worker.getTaskId()));
        }
        for (var thread : threads.get()) {
            if (thread == Thread.currentThread() || !thread.isAlive()) continue;
            if (target.classOwned(thread)) out.add(Reason.of(MessageKey.RESIDUE_THREAD, thread.getName(), "플러그인 클래스"));
            else if (holdsLoader(target, thread.getContextClassLoader())) out.add(Reason.of(MessageKey.RESIDUE_THREAD_LOADER, thread.getName()));
        }
        return out;
    }

    private static boolean holdsLoader(TargetRef target, ClassLoader loader) {
        if (loader == null) return false;
        for (var own : target.loaders()) if (own == loader) return true;
        return false;
    }
}
