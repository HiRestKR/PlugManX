package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.craftbukkit.scheduler.CraftScheduler;
import org.bukkit.craftbukkit.scheduler.CraftTask;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server's own scheduler, turned by hand: neither of its queues keeps a task of a plugin as its head. */
class SchedulerHeadTest {
    private final CraftScheduler scheduler = new CraftScheduler();
    private final CraftScheduler async = Internals.resolve().schedulers().asyncHalf(scheduler);
    private final Plugin plugin = FakePlugins.plugin("Target");

    private static Object field(Class<?> owner, Object of, String name) throws ReflectiveOperationException {
        var field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(of);
    }

    private static CraftTask head(CraftScheduler of) throws ReflectiveOperationException {
        return (CraftTask) field(CraftScheduler.class, of, "head");
    }

    private void tick() throws Exception {
        scheduler.mainThreadHeartbeat();
        settle();
    }

    /** Everything that was handed to the async part's own thread so far has run. */
    private void settle() throws Exception {
        var done = new FutureTask<>(() -> null);
        ((java.util.concurrent.Executor) field(async.getClass(), async, "management")).execute(done);
        done.get();
    }

    @Test
    void theAsyncPartIsAnotherQueue() {
        assertNotNull(async);
        assertTrue(async != scheduler);
        assertSame(async, Internals.resolve().schedulers().asyncHalf(async));
    }

    @Test
    void afterACancellationTheHeadsHoldNothingOfThePlugin() throws Exception {
        scheduler.runTaskLaterAsynchronously(plugin, () -> {
        }, 1000);
        scheduler.runTaskLater(plugin, () -> {
        }, 1000);
        tick();
        scheduler.cancelTasks(plugin);
        tick();
        assertSame(plugin, head(async).getOwner(), "control: the server keeps it");

        ResidualDisable.releaseHead(scheduler, Internals.resolve().schedulers());
        settle();
        tick();

        for (var part : List.of(scheduler, async)) {
            assertNull(head(part).getOwner());
            assertEquals(-1, head(part).getTaskId());
        }
        var kept = (FutureTask<?>) head(async).rTask;
        assertTrue(kept.isCancelled(), "a cancelled task of the JDK has let go of its code");
        assertEquals(List.of(), scheduler.getPendingTasks());
    }

    @Test
    void tasksOfOthersStillRun() throws Exception {
        var ran = new AtomicInteger();
        var other = FakePlugins.plugin("Other");
        scheduler.runTaskLater(other, ran::incrementAndGet, 2);
        var latch = new java.util.concurrent.CountDownLatch(1);
        scheduler.runTaskLaterAsynchronously(other, latch::countDown, 2);
        ResidualDisable.releaseHead(scheduler, Internals.resolve().schedulers());
        for (var i = 0; i < 4; i++) tick();
        assertEquals(1, ran.get());
        assertTrue(latch.await(60, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test
    void aQueuedTaskRunsOnceAndIsDropped() throws Exception {
        for (var part : List.of(scheduler, async)) {
            var ran = new AtomicInteger();
            Internals.resolve().schedulers().queueSystemTask(part, ran::incrementAndGet);
            tick();
            tick();
            assertEquals(1, ran.get());
            assertEquals(List.of(), part.getPendingTasks());
        }
    }

    @Test
    void aSchedulerThatIsNotTheServersIsOnlyAskedToCancel() {
        var calls = new ArrayList<String>();
        var foreign = (BukkitScheduler) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{BukkitScheduler.class}, (p, m, a) -> {
            calls.add(m.getName() + a[0]);
            return null;
        });
        ResidualDisable.releaseHead(foreign, Internals.resolve().schedulers());
        assertEquals(List.of("cancelTask" + Integer.MAX_VALUE), calls);
    }
}
