package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GATE and SAVE of a bundle, and the way out when GATE says no. After a refusal nothing was touched: the prepared jars
 * are discarded, the update files go back (async, before the result completes) and no hook or finish call happens.
 * The way out is taken once and ends once, whoever gets there first: the async task, a shutdown, or a crash.
 */
final class Gate {
    /**
     * How long a shutdown on the main thread waits for an update install that still runs (it then takes its moves back
     * on its own thread).
     */
    private static final Duration STOP_WAIT = Duration.ofSeconds(2);
    private static final Duration ASYNC_WAIT = Duration.ofSeconds(30);
    private final BundleState s;
    private final AtomicBoolean leaving = new AtomicBoolean();
    private final AtomicBoolean left = new AtomicBoolean();

    Gate(BundleState s) {
        this.s = s;
    }

    BundleState.Next gate() {
        Reason reason;
        try (var scope = s.clock.enter(Step.PLAN, PluginId.OPERATION)) {
            reason = refusal();
        }
        if (reason != null) return refuse(reason, PluginId.OPERATION, false);
        for (var id : s.members()) s.before.put(id, s.listed(id));
        var op = s.plan.op();
        if (EnumSet.of(Op.RELOAD, Op.RESTART, Op.UNLOAD, Op.DISABLE).contains(op)) {
            for (var id : s.plan.unloadOrder()) {
                if (enabled(id) && refuses(id)) return refuseGentle(id);
            }
        }
        var late = s.problem.get() != null ? s.problem.get() : s.run.cancelled() ? Reason.of(MessageKey.ERROR_CANCELLED) : null;
        if (late != null) return refuse(late, PluginId.OPERATION, false);
        s.pastGate = true;
        try (var code = s.clock.pluginCode(Step.PLAN, PluginId.OPERATION)) {
            s.env.platform().hooks().before(op, new ArrayList<>(s.members()), s.plan.options());
        } catch (Throwable t) {
            s.hookFailed("before", t);
        }
        s.hooked = true;
        s.opId = op.name().toLowerCase() + "-" + System.identityHashCode(s);
        save();
        return s.changes.down();
    }

    private boolean enabled(PluginId id) {
        return s.before.get(id).map(info -> info.state() == PluginState.ENABLED).orElse(false);
    }

    private boolean refuses(PluginId id) {
        try (var code = s.clock.pluginCode(Step.PLAN, id)) {
            var no = s.env.platform().hooks().askUnload(id);
            return no != null && no.isPresent();
        } catch (Throwable t) {
            s.hookFailed("askUnload", t);
            return false;
        }
    }

    private Reason refusal() {
        var found = s.problem.get();
        if (found != null) return found;
        if (s.run.cancelled()) return Reason.of(MessageKey.ERROR_CANCELLED);
        try {
            if (s.stopMode || s.run.stopped() || s.env.platform().stopping()) return Reason.of(MessageKey.ERROR_STOPPING);
            var current = s.files.current(s.run.plan().jars());
            var measured = s.env.fingerprintNow().apply(s.run.fingerprintPlan(s.self), current);
            if (measured == null || !measured.equals(s.run.expectedFingerprint(s.self))) return Reason.of(MessageKey.ERROR_PLAN_STALE);
            return s.stamps.same(s.plan.loadOrder(), current) ? null : Reason.of(MessageKey.ERROR_PLAN_STALE);
        } catch (Throwable t) {
            return Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t));
        }
    }

    private void save() {
        if (!EnumSet.of(Op.RELOAD, Op.RESTART).contains(s.plan.op())) return;
        var running = new LinkedHashMap<PluginId, String>();
        for (var id : s.plan.unloadOrder()) s.before.get(id).filter(info -> info.state() == PluginState.ENABLED).ifPresent(info -> running.put(id, info.version()));
        try (var scope = s.clock.enter(Step.STATE_SAVE, PluginId.OPERATION)) {
            s.env.state().open(s.opId, running);
            for (var id : running.keySet()) {
                try (var code = s.clock.pluginCode(Step.STATE_SAVE, id)) {
                    s.env.platform().hooks().collectState(id, s.env.state().writer(id));
                } catch (Throwable t) {
                    s.guard("state", () -> s.env.state().drop(id));
                    s.env.console().accept(Reason.of(MessageKey.STATE_KEEPER_FAILED, id.name(), Fault.text(t)));
                }
            }
            s.env.state().seal();
        } catch (Throwable t) {
            s.hookFailed("state", t);
        }
    }

    // ---- refusal ----

    private BundleState.Next refuseGentle(PluginId id) {
        var skip = s.run.isAll();
        if (skip) {
            for (var member : s.members())
                s.ledger.skipped.add(new Skip(member, Reason.of(member.equals(id) ? MessageKey.SKIP_GENTLE : MessageKey.SKIP_DEPENDENT_SKIPPED)));
        }
        return refuse(Reason.of(MessageKey.UNLOAD_GENTLE_FAILED, id.name()), id, skip);
    }

    /**
     * Ends the bundle with nothing touched.
     */
    BundleState.Next refuse(Reason reason, PluginId at, boolean skip) {
        s.phase = BundleState.Phase.REFUSING;
        s.fatal = reason.key() == MessageKey.ERROR_CANCELLED || reason.key() == MessageKey.ERROR_STOPPING
            || (reason.key() == MessageKey.ERROR_PLAN_STALE && s.index == 0);
        if (!skip) s.ledger.failure(Step.PLAN, at, s.plain(reason), List.of());
        s.discardBook();
        leave();
        return BundleState.Next.WAIT;
    }

    /**
     * The way out of a bundle that touched nothing: the update files go back and the pins are released off the main
     * thread, then the result is reported on it. At shutdown, or when no task can be scheduled, everything happens at
     * once on this thread. Starts once.
     */
    void leave() {
        s.phase = BundleState.Phase.REFUSING;
        if (!leaving.compareAndSet(false, true)) return;
        if (s.stopMode) {
            leaveNow();
            return;
        }
        try {
            s.env.platform().tasks().async(() -> {
                takeBack(ASYNC_WAIT);
                try {
                    s.env.platform().tasks().main(this::end);
                } catch (Throwable t) {
                    end();
                }
            });
        } catch (Throwable t) {
            leaveNow();
        }
    }

    /**
     * Shutdown: what the async part of {@link #leave} has not done yet is done here, and the bundle ends now.
     */
    void leaveNow() {
        leaving.set(true);
        takeBack(STOP_WAIT);
        end();
    }

    private void takeBack(Duration wait) {
        s.guard("undo", () -> s.files.undo(wait));
        s.guard("unpin", s.sources::release);
        s.guard("copies", s.copies::flushUntouched);
    }

    /**
     * The bundle is over without having started: reports the result of nothing done. Once; what it throws ends the
     * operation instead of blocking the queue.
     */
    private void end() {
        if (!left.compareAndSet(false, true)) return;
        try {
            s.phase = BundleState.Phase.DONE;
            s.run.bundleDone(s.self, s.finishing.result(), () -> {
            }, s.fatal);
        } catch (Throwable t) {
            s.run.broke(t);
        }
    }
}
