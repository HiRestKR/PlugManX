package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The real global scheduler (tick, deadline lists) and real entity scheduler tables; no server needed. */
class TaskCleanerTest {
    private static final Internals INTERNALS = Internals.resolve();

    private FoliaGlobalRegionScheduler global;
    private Plugin target;
    private Plugin lookalike;
    private Plugin other;
    private Plugin engine;
    private DeadlineCapture capture;
    private List<String> ran;
    private List<EntityScheduler> entityList;
    private TaskCleaner cleaner;

    @BeforeEach
    void setUp() {
        global = new FoliaGlobalRegionScheduler();
        target = FakePlugins.plugin("Target");
        lookalike = FakePlugins.plugin("Target");
        other = FakePlugins.plugin("Other");
        engine = FakePlugins.plugin("Engine");
        capture = new DeadlineCapture(INTERNALS.schedulers(), global);
        ran = new ArrayList<>();
        entityList = new ArrayList<>();
        cleaner = new TaskCleaner(INTERNALS.schedulers(), global, capture, () -> entityList);
    }

    private TargetRef ref(ClassLoader... loaders) {
        return new TargetRef(target.getPluginMeta(), target, List.of(loaders));
    }

    private void tick(int times) {
        for (var i = 0; i < times; i++) global.tick();
    }

    private int entriesInTable(Plugin owner) {
        var count = 0;
        synchronized (INTERNALS.schedulers().globalLock(global)) {
            for (var list : INTERNALS.schedulers().globalTasks(global).values()) {
                for (var task : list) if (task.getOwningPlugin() == owner) count++;
            }
        }
        return count;
    }

    /** Everything due in tick 2, engine task first, as in spike S1b; one more target task is due later. */
    private ScheduledTask scheduleDueTogether(Runnable engineBody) {
        var queued = global.runDelayed(engine, task -> {
            ran.add("engine");
            engineBody.run();
        }, 2);
        global.runDelayed(target, task -> ran.add("target once"), 2);
        global.runAtFixedRate(target, task -> ran.add("target repeating"), 2, 1);
        global.runDelayed(lookalike, task -> ran.add("lookalike"), 2);
        global.runDelayed(other, task -> ran.add("other"), 2);
        global.runDelayed(target, task -> ran.add("target later"), 6);
        return queued;
    }

    @Test
    void withoutTheSavedListTasksDueInTheSameTickStillRun() {
        scheduleDueTogether(() -> {
            global.cancelTasks(target);
            sweepOnlyTable();
        });
        tick(8);
        assertTrue(ran.contains("target once"), "the control: the bug of spike S1b is real, " + ran);
        assertTrue(ran.contains("target repeating"));
    }

    private void sweepOnlyTable() {
        cleaner.sweepGlobal(ref());
    }

    @Test
    void theSavedListCancelsTargetTasksDueInTheSameTick() {
        var report = new Holder();
        var queued = scheduleDueTogether(() -> report.value = new Cleaner(List.of(cleaner), reason -> "").run(ref()));
        assertTrue(capture.capture(queued));
        tick(8);
        assertEquals(List.of("engine", "lookalike", "other"), ran, "target tasks never ran, others did");
        assertEquals(List.of(new CleanCount("global-tasks", 3)), report.value.counts(), "2 cancelled in the list, 1 swept");
        assertFalse(report.value.withErrors(), () -> report.value.failures().toString());
        assertEquals(0, entriesInTable(target));
        assertEquals(0, entriesInTable(lookalike), "a plugin of the same name that is not the target is untouched or already ran");
    }

    private static final class Holder {
        CleanReport value;
    }

    @Test
    void aSecondRunFindsNothingMore() {
        var report = new Holder();
        var queued = scheduleDueTogether(() -> {
            new Cleaner(List.of(cleaner), reason -> "").run(ref());
            report.value = new Cleaner(List.of(cleaner), reason -> "").run(ref());
        });
        capture.capture(queued);
        tick(2);
        assertEquals(List.of(), report.value.counts());
        assertEquals(List.of(), report.value.failures());
    }

    @Test
    void theSweepRemovesTargetEntriesOnlyAndEmptyListsGoAway() {
        global.runDelayed(target, task -> ran.add("t"), 3);
        global.runAtFixedRate(target, task -> ran.add("t"), 4, 2);
        global.runDelayed(lookalike, task -> ran.add("l"), 4);
        global.runDelayed(other, task -> ran.add("o"), 5);
        assertEquals(2, cleaner.sweepGlobal(ref()));
        assertEquals(0, cleaner.sweepGlobal(ref()));
        synchronized (INTERNALS.schedulers().globalLock(global)) {
            assertEquals(2, INTERNALS.schedulers().globalTasks(global).size(), "the list of tick 3 is gone");
        }
        tick(6);
        assertEquals(List.of("l", "o"), ran);
    }

    @Test
    void theSavedListIsNotChangedWhileTheServerWalksIt() {
        var sizes = new ArrayList<Integer>();
        var queued = scheduleDueTogether(() -> sizes.add(capture.entries().size()));
        capture.capture(queued);
        var before = capture.entries().size();
        tick(2);
        assertEquals(before, sizes.getFirst());
        assertEquals(5, before);
    }

    @Test
    void captureOfATaskThatIsNotQueuedKeepsNothing() {
        var queued = global.runDelayed(engine, task -> {
        }, 1);
        tick(1);
        assertFalse(capture.capture(queued));
        assertEquals(List.of(), capture.entries());
        assertTrue(capture.capture(global.runDelayed(engine, task -> {
        }, 3)));
        capture.clear();
        assertEquals(List.of(), capture.entries());
    }

    // ---- entity schedulers ----

    private static EntityScheduler scheduler() throws ReflectiveOperationException {
        var factory = sun.reflect.ReflectionFactory.getReflectionFactory();
        var make = factory.newConstructorForSerialization(EntityScheduler.class, Object.class.getDeclaredConstructor());
        var scheduler = (EntityScheduler) make.newInstance();
        set(scheduler, "stateLock", new Object());
        set(scheduler, "oneTimeDelayed", new Long2ObjectOpenHashMap<>());
        set(scheduler, "currentlyExecuting", new ArrayDeque<>());
        return scheduler;
    }

    private static void set(Object owner, String field, Object value) throws ReflectiveOperationException {
        Field f = owner.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(owner, value);
    }

    private static Object entry(Consumer<?> run, Consumer<?> retired) throws ReflectiveOperationException {
        var type = Class.forName(EntityScheduler.class.getName() + "$ScheduledTask");
        Constructor<?> make = type.getDeclaredConstructor(Consumer.class, Consumer.class);
        make.setAccessible(true);
        return make.newInstance(run, retired);
    }

    @SuppressWarnings("unchecked")
    private static void delayed(EntityScheduler scheduler, long tick, Object entry) {
        var map = INTERNALS.schedulers().entityTasks(scheduler);
        map.computeIfAbsent(tick, (long key) -> new ArrayList<>()).add(entry);
    }

    /** A callback that is a ScheduledTask of one plugin, as the server's own wrapper for plugin tasks is. */
    private record PluginTask(Plugin owner) implements ScheduledTask, Consumer<Object> {
        @Override
        public Plugin getOwningPlugin() {
            return owner;
        }

        @Override
        public boolean isRepeatingTask() {
            return false;
        }

        @Override
        public CancelledState cancel() {
            return CancelledState.CANCELLED_BY_CALLER;
        }

        @Override
        public ExecutionState getExecutionState() {
            return ExecutionState.IDLE;
        }

        @Override
        public void accept(Object entity) {
        }
    }

    private int pending(EntityScheduler scheduler) {
        return INTERNALS.schedulers().entityTasks(scheduler).values().stream().mapToInt(List::size).sum()
            + INTERNALS.schedulers().currentlyExecuting(scheduler).size();
    }

    @Test
    void entityEntriesOfTheTargetAreRemovedByOwnerAndByLoader() throws ReflectiveOperationException {
        var own = new IsolatedLoader(Marker.class);
        var scheduler = scheduler();
        var second = scheduler();
        entityList.add(scheduler);
        entityList.add(scheduler);
        entityList.add(second);
        delayed(scheduler, 5, entry(new PluginTask(target), null));
        delayed(scheduler, 5, entry(new PluginTask(lookalike), null));
        delayed(scheduler, 5, entry(new PluginTask(other), null));
        delayed(scheduler, 6, entry((Consumer<Object>) own.instance(Marker.class), null));
        delayed(scheduler, 7, entry(new Marker(), (Consumer<Object>) own.instance(Marker.class)));
        delayed(second, 3, entry(new PluginTask(target), null));
        INTERNALS.schedulers().currentlyExecuting(second).add(entry(new PluginTask(target), null));
        INTERNALS.schedulers().currentlyExecuting(second).add(entry(new PluginTask(other), null));

        var report = new Cleaner(List.of(cleaner), reason -> "").run(ref(own));

        assertEquals(List.of(new CleanCount("entity-tasks", 5)), report.counts());
        assertEquals(List.of(), report.failures());
        assertEquals(2, pending(scheduler), "the lookalike's and the other plugin's entries stay");
        assertEquals(1, pending(second));
        synchronized (INTERNALS.schedulers().entityLock(scheduler)) {
            assertEquals(1, INTERNALS.schedulers().entityTasks(scheduler).size(), "empty lists are removed");
        }
        assertEquals(List.of(), new Cleaner(List.of(cleaner), reason -> "").run(ref(own)).counts(), "idempotent");
    }

    @Test
    void aLambdaThatCapturedAPluginGivesItUp() throws ReflectiveOperationException {
        Plugin captured = target;
        Runnable lambda = () -> captured.getName();
        assertSame(target, EntityTasks.capturedPlugin(lambda));
        Runnable none = () -> {
        };
        assertNull(EntityTasks.capturedPlugin(none));
        assertFalse(EntityTasks.isServerWrapper(lambda.getClass()), "a plugin's own lambda is not the server's wrapper");
        assertNotNull(lambda);
    }
}
