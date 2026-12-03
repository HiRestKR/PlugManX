package kr.hirest.plugman.paper.clean;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.OwnedThread;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitWorker;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuietCheckTest {
    private final Plugin target = FakePlugins.plugin("Target");
    private final Plugin other = FakePlugins.plugin("Other");
    private final IsolatedLoader own = new IsolatedLoader(OwnedThread.class);
    private final TargetRef ref = new TargetRef(target.getPluginMeta(), target, List.of(own));
    private final List<ScheduledTask> async = new ArrayList<>();
    private final List<BukkitWorker> workers = new ArrayList<>();
    private final List<Thread> threads = new ArrayList<>();
    private final QuietCheck check = new QuietCheck(() -> async, () -> workers, () -> threads);

    private ScheduledTask asyncTask(Plugin owner, ScheduledTask.ExecutionState state) {
        return (ScheduledTask) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ScheduledTask.class}, (p, m, a) -> switch (m.getName()) {
            case "getOwningPlugin" -> owner;
            case "getExecutionState" -> state;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    private BukkitWorker worker(Plugin owner, int id) {
        return (BukkitWorker) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{BukkitWorker.class}, (p, m, a) -> switch (m.getName()) {
            case "getOwner" -> owner;
            case "getTaskId" -> id;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void nothingRunningMeansQuiet() {
        async.add(asyncTask(target, ScheduledTask.ExecutionState.IDLE));
        async.add(asyncTask(target, ScheduledTask.ExecutionState.CANCELLED));
        async.add(asyncTask(other, ScheduledTask.ExecutionState.RUNNING));
        workers.add(worker(other, 3));
        assertTrue(check.quiet(ref));
        assertTrue(check.busy(ref).isEmpty());
    }

    @Test
    void anAsyncTaskOfTheTargetThatExecutesIsBusyAlsoWhenCancelledWhileRunning() {
        async.add(asyncTask(target, ScheduledTask.ExecutionState.RUNNING));
        async.add(asyncTask(target, ScheduledTask.ExecutionState.CANCELLED_RUNNING));
        async.add(asyncTask(FakePlugins.plugin("Target"), ScheduledTask.ExecutionState.RUNNING));
        assertFalse(check.quiet(ref));
        assertEquals(2, check.busy(ref).size(), "the same-name plugin is another plugin");
    }

    @Test
    void aBukkitWorkerOfTheTargetIsBusy() {
        workers.add(worker(target, 7));
        workers.add(worker(other, 8));
        var busy = check.busy(ref);
        assertEquals(1, busy.size());
        assertTrue(busy.getFirst().args().getFirst().toString().contains("7"));
    }

    @Test
    void aLiveThreadOfAClassOfTheTargetOrWithItsContextLoaderIsBusy() throws Exception {
        var ownThread = (Thread) own.instance(OwnedThread.class);
        var loaderThread = new OwnedThread();
        loaderThread.setContextClassLoader(own);
        var foreign = new OwnedThread();
        threads.addAll(List.of(ownThread, loaderThread, foreign));
        for (var thread : threads) thread.start();
        try {
            var busy = check.busy(ref);
            assertEquals(2, busy.size());
            assertEquals("residue.thread", busy.get(0).key().path());
            assertEquals("residue.thread-loader", busy.get(1).key().path());
        } finally {
            for (var thread : threads) {
                thread.interrupt();
                thread.join(60_000);
            }
        }
        assertTrue(check.quiet(ref), "threads that ended are not busy");
    }

    @Test
    void theSnapshotHoldsTheLoadersWeaklyAndIsQuietWhenTheyAreGone() {
        async.add(asyncTask(target, ScheduledTask.ExecutionState.RUNNING));
        var snapshot = check.snapshot(ref);
        assertFalse(check.quiet(snapshot));
        async.clear();
        assertTrue(check.quiet(snapshot));
        var fields = QuietCheck.Snapshot.class.getDeclaredFields();
        for (var field : fields) {
            assertFalse(ClassLoader.class.isAssignableFrom(field.getType()) || TargetRef.class.isAssignableFrom(field.getType()), field.getName());
        }
    }
}
