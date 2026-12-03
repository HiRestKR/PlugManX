package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaEntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.MissingInternalException;
import kr.hirest.plugman.paper.check.SchedulerInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import net.minecraft.server.MinecraftServer;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Predicate;

/**
 * Entries of entity schedulers that belong to a target (design step 6, 06 A14). An entry is the target's when its run
 * callback is a {@code ScheduledTask} of the target, when the callback or the retire callback was defined by the
 * target's loaders, or when it is the server's wrapper lambda that captured the target's plugin. A wrapper whose plugin
 * cannot be read is left in place and reported as a count: the deadline key of an entry is relative to the scheduler's
 * own private tick, which says nothing to a reader.
 */
final class EntityTasks {
    private enum Verdict {OWNED, FOREIGN, UNREADABLE}

    private final SchedulerInternals internals;
    private final Predicate<Class<?>> serverWrapper;

    EntityTasks(SchedulerInternals internals, Predicate<Class<?>> serverWrapper) {
        this.internals = internals;
        this.serverWrapper = serverWrapper;
    }

    /** Every scheduler that has tasks right now, from the server's tick list. Needs a running server. */
    static List<EntityScheduler> tickList() {
        return List.of(MinecraftServer.getServer().entitySchedulerTickList.getAllSchedulers());
    }

    /** Removes the target's entries from all schedulers; each scheduler is visited once and guarded on its own. */
    void clean(TargetRef target, Collection<? extends EntityScheduler> schedulers, CleanRun run, Failures failures) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<EntityScheduler, Boolean>());
        var unreadable = new int[1];
        var queueMissing = false;
        for (var scheduler : schedulers) {
            if (!seen.add(scheduler)) continue;
            var missing = new boolean[1];
            failures.attempt(() -> {
                synchronized (internals.entityLock(scheduler)) {
                    removeDelayed(target, scheduler, run, unreadable);
                    try {
                        removeFrom(internals.currentlyExecuting(scheduler), target, run, unreadable);
                    } catch (MissingInternalException e) {
                        missing[0] = true;
                    }
                }
            });
            queueMissing |= missing[0];
        }
        if (unreadable[0] > 0) {
            run.residue(MessageKey.RESIDUE_REMAINING, "엔티티 스케줄러 작업", String.valueOf(unreadable[0]), "소유자를 읽을 수 없음");
        }
        if (queueMissing) run.residue(MessageKey.RESIDUE_TASK, "EntityScheduler.currentlyExecuting");
    }

    private void removeDelayed(TargetRef target, EntityScheduler scheduler, CleanRun run, int[] unreadable) {
        var entries = internals.entityTasks(scheduler).long2ObjectEntrySet().iterator();
        while (entries.hasNext()) {
            var list = entries.next().getValue();
            removeFrom(list, target, run, unreadable);
            if (list.isEmpty()) entries.remove();
        }
    }

    private void removeFrom(Collection<Object> tasks, TargetRef target, CleanRun run, int[] unreadable) {
        var doomed = new ArrayList<Object>();
        for (var task : tasks) {
            switch (verdict(target, task)) {
                case OWNED -> doomed.add(task);
                case UNREADABLE -> unreadable[0]++;
                case FOREIGN -> {
                }
            }
        }
        if (doomed.isEmpty()) return;
        tasks.removeIf(task -> {
            for (var owned : doomed) if (owned == task) return true;
            return false;
        });
        run.count(MessageKey.CLEAN_ENTITY_TASKS, doomed.size());
    }

    private Verdict verdict(TargetRef target, Object entry) {
        var run = internals.taskRun(entry);
        var retired = internals.taskRetired(entry);
        if (run instanceof ScheduledTask task) return target.owns(task.getOwningPlugin()) ? Verdict.OWNED : Verdict.FOREIGN;
        if (target.classOwned(run) || target.classOwned(retired)) return Verdict.OWNED;
        if (run == null || !serverWrapper.test(run.getClass())) return Verdict.FOREIGN;
        try {
            var captured = capturedPlugin(run);
            if (captured == null) return Verdict.UNREADABLE;
            return target.owns(captured) ? Verdict.OWNED : Verdict.FOREIGN;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Verdict.UNREADABLE;
        }
    }

    /** The hidden lambda class of {@code FoliaEntityScheduler.wrap}. */
    static boolean isServerWrapper(Class<?> type) {
        return type.isHidden() && type.getName().startsWith(FoliaEntityScheduler.class.getName());
    }

    /** The plugin a lambda captured, or null when it has no field of that kind. */
    static Plugin capturedPlugin(Object lambda) throws ReflectiveOperationException {
        for (Field field : lambda.getClass().getDeclaredFields()) {
            if (!Plugin.class.isAssignableFrom(field.getType())) continue;
            field.setAccessible(true);
            return (Plugin) field.get(lambda);
        }
        return null;
    }
}
