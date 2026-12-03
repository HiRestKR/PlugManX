package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;

import java.util.List;

/**
 * One bundle of an operation, from PREPARE to POST. Hooks.before, finishOperation and Hooks.after happen once per bundle
 * (K14). PREPARE runs off the main thread; every other step runs in a task of {@code Tasks.main}. A step that must wait
 * (a quiet plugin, a prepare, the data reload) gives the task back and is called again; at most one task of the bundle
 * is queued, so a tick runs it once.
 * <pre>
 * PREPARING (async) -> GATE -> SAVE, DOWN -> QUIET -> UP -> DATA -> FINISH + POST -> TRACK (async)
 *                        |                  DOWN or UP failed: ROLLBACK_PREPARING (async) -> QUIET -> ROLLBACK_LOAD -> DATA
 *                        +-> REFUSING (async: update files go back) -> done, nothing touched
 * </pre>
 * Every call into the engine, the hooks, the store and the state vault is guarded against anything thrown, Errors
 * included: it becomes a failure, and the bundle always ends.
 */
final class BundleRun {
    private final BundleState s;

    BundleRun(OperationEnv env, OperationRun run, Plan plan, int index, PlanStamps stamps) {
        s = new BundleState(env, this, run, plan, index, stamps);
    }

    int index() {
        return s.index;
    }

    Plan plan() {
        return s.plan;
    }

    /**
     * Main thread: a step of this bundle is running right now (plugin code that it called may have asked for shutdown).
     */
    boolean pumping() {
        return s.pumping;
    }

    boolean finished() {
        return s.phase == BundleState.Phase.DONE;
    }

    /**
     * Main thread: notes which file every member that runs was loaded from, then PREPARE starts off the main thread.
     */
    void start() {
        try {
            for (var id : s.members()) s.listed(id).ifPresent(info -> s.copies.running(info));
            for (var id : s.plan.loadOrder()) s.listed(id).ifPresent(info -> s.loadedFrom.put(id, s.env.store().origin(info)));
            s.env.platform().tasks().async(new BundlePrepare(s)::run);
        } catch (Throwable t) {
            s.problem(Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t)));
        }
    }

    /**
     * Any thread. Before SAVE the bundle is refused in its next main task; later nothing happens.
     */
    void cancel() {
        if (!s.pastGate) s.problem(Reason.of(MessageKey.ERROR_CANCELLED));
    }

    /**
     * Shutdown, on the main thread (contract K23): the steps that are left run at once. What waits for the server is
     * given up: no prepare is waited for, a plugin is asked once more whether it is quiet and not loaded when it is not,
     * and when the server itself stops nothing is loaded at all. A refusal that still waits for its files to go back is
     * finished here.
     */
    void stop() {
        s.stopMode = true;
        try {
            s.serverStopping = s.env.platform().stopping();
        } catch (Throwable t) {
            s.serverStopping = true;
        }
        if (s.pumping) return;
        s.drainLate();
        if (s.phase == BundleState.Phase.DONE) return;
        if (s.phase == BundleState.Phase.REFUSING) {
            s.gate.leaveNow();
            return;
        }
        if (!s.pumping && !s.askedThisTick()) s.asked.clear();
        if (s.phase == BundleState.Phase.PREPARING && !(s.prepareDone && s.book.settled())) s.problem.compareAndSet(null, Reason.of(MessageKey.ERROR_STOPPING));
        pump();
    }

    /**
     * The machine is broken and nothing of it runs any more; see {@link Finishing#finishBroken}.
     */
    void finishBroken() {
        s.finishing.finishBroken();
    }

    void pump() {
        var nested = s.pumping;
        s.pumping = true;
        try {
            for (var i = 0; i < 10_000; i++) {
                var next = step();
                if (next == BundleState.Next.NOW) continue;
                if (next == BundleState.Next.TICK) {
                    if (s.stopMode) continue;
                    s.schedule();
                }
                return;
            }
            throw new IllegalStateException("the bundle does not settle");
        } catch (Throwable t) {
            crash(t);
        } finally {
            s.pumping = nested;
        }
    }

    private BundleState.Next step() {
        return switch (s.phase) {
            case PREPARING -> {
                if (!s.hasProblem() && !(s.prepareDone && s.book.settled())) yield BundleState.Next.WAIT;
                s.phase = BundleState.Phase.GATE;
                yield BundleState.Next.NOW;
            }
            case GATE -> s.gate.gate();
            case QUIET -> s.changes.quiet();
            case UP -> s.changes.up();
            case ROLLBACK_PREPARING -> s.rollback.waitPrepared();
            case ROLLBACK_LOAD -> s.rollback.load();
            case DATA -> s.finishing.data();
            case DATA_WAIT -> s.finishing.dataWait();
            case FINISH -> s.finishing.finish();
            case REFUSING, DONE -> BundleState.Next.WAIT;
        };
    }

    /**
     * A defect inside the machine. Prepared jars are discarded and pinned jars released. Before Hooks.before nothing was
     * touched, so the bundle leaves like a refusal and its update files go back; later what was touched is recorded as
     * down, and FINISH and POST still happen. A second defect ends the whole operation.
     */
    private void crash(Throwable t) {
        try {
            s.ledger.failure(Step.PLAN, PluginId.OPERATION, s.text(MessageKey.FAILURE_INTERNAL, "PlugManX", Fault.text(t)), List.of());
            s.hookFailed("machine", t);
            if (s.crashed || s.phase == BundleState.Phase.DONE) {
                s.run.broke(t);
                return;
            }
            s.crashed = true;
            s.guard("discard", s::discardBook);
            if (!s.hooked) {
                s.gate.leave();
                return;
            }
            s.guard("unpin", s.sources::release);
            s.rollback.markDown();
            s.phase = BundleState.Phase.FINISH;
            pump();
        } catch (Throwable again) {
            s.run.broke(again);
        }
    }
}
