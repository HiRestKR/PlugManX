package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * DATA, FINISH and POST of a bundle, and the result. finishOperation and Hooks.after happen once (K14), also after a
 * failure or a crash; the one case that skips them is a stopping server while the data reload still runs (K23).
 */
final class Finishing {
    private final BundleState s;
    private CompletableFuture<List<CleanCount>> dataFuture;
    private boolean finished;
    private boolean afterDone;

    Finishing(BundleState s) {
        this.s = s;
    }

    BundleState.Next data() {
        s.phase = BundleState.Phase.FINISH;
        if (!s.plan.options().data() || !s.rollback.somethingLoaded()) return BundleState.Next.NOW;
        var started = s.attempt(Step.DATA, PluginId.OPERATION, () -> s.env.platform().engine().dataReload(s.clock));
        if (!started.ok()) {
            s.ledger.fault(started.fault());
            return BundleState.Next.NOW;
        }
        dataFuture = started.value();
        dataFuture.whenComplete((counts, error) -> s.schedule());
        s.phase = BundleState.Phase.DATA_WAIT;
        return BundleState.Next.NOW;
    }

    BundleState.Next dataWait() {
        if (s.stopMode && s.serverStopping || !dataFuture.isDone()) {
            if (!s.stopMode) return BundleState.Next.WAIT;
            if (!dataFuture.isDone()) s.ledger.failure(Step.DATA, PluginId.OPERATION, s.text(MessageKey.FAILURE_STOPPED, "PlugManX"), List.of());
            if (s.serverStopping) {
                s.guard("state", s.env.state()::discard);
                return end();
            }
            s.phase = BundleState.Phase.FINISH;
            return BundleState.Next.NOW;
        }
        try {
            s.addCounts(dataFuture.join());
        } catch (CompletionException | CancellationException e) {
            s.ledger.failure(Step.DATA, PluginId.OPERATION, Fault.text(e), List.of());
        }
        s.phase = BundleState.Phase.FINISH;
        return BundleState.Next.NOW;
    }

    /**
     * The machine is broken: the engine must still not keep what the operation left in it. Main thread. Safe to call at
     * any time; does nothing when Hooks.before was not called or the operation is finished already.
     */
    void finishBroken() {
        if (!s.hooked || finished) return;
        finished = true;
        try {
            s.env.platform().engine().finishOperation(s.clock);
        } catch (Throwable t) {
            s.hookFailed("finish", t);
        }
    }

    BundleState.Next finish() {
        if (!finished) {
            finished = true;
            var done = s.attempt(Step.FINISH, PluginId.OPERATION, () -> s.env.platform().engine().finishOperation(s.clock));
            if (done.ok()) {
                s.addCounts(done.value().cleaned());
                s.ledger.residues.addAll(done.value().residues());
                s.ledger.resent += done.value().resent();
                s.ledger.resendSkipped += done.value().resendSkipped();
            } else {
                s.ledger.fault(done.fault());
            }
        }
        if (!afterDone && s.hooked) {
            afterDone = true;
            try (var code = s.clock.pluginCode(Step.FINISH, PluginId.OPERATION)) {
                s.env.platform().hooks().after(result());
            } catch (Throwable t) {
                s.hookFailed("after", t);
            } finally {
                closeState();
            }
        }
        return end();
    }

    private BundleState.Next end() {
        var kept = new ArrayList<PluginInfo>();
        for (var id : s.members()) {
            if (s.loadedNow.contains(id) || s.rollback.restored.contains(id)) s.listed(id).ifPresent(kept::add);
        }
        var done = result();
        var running = new ArrayList<java.nio.file.Path>();
        for (var id : s.members()) s.listed(id).ifPresent(info -> running.add(info.jar()));
        s.guard("copies", () -> s.copies.settle(running));
        var captured = s.run.captures().expect(kept.stream().map(PluginInfo::id).toList());
        s.phase = BundleState.Phase.DONE;
        try {
            s.run.bundleDone(s.self, done, new Track(s, kept, done, captured), s.fatal);
        } catch (Throwable t) {
            captured.run();
            throw t;
        }
        return BundleState.Next.WAIT;
    }

    private void closeState() {
        if (s.opId == null || !EnumSet.of(Op.RELOAD, Op.RESTART).contains(s.plan.op())) return;
        try {
            s.env.state().close(s.opId).forEach(reason -> s.ledger.residues.add(s.plain(reason)));
        } catch (Throwable t) {
            s.hookFailed("state", t);
        }
    }

    // ---- result ----

    Result result() {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        for (var id : s.members()) outcomes.put(id, outcome(id));
        var counts = new ArrayList<>(s.ledger.counts);
        counts.addAll(s.clock.cleaned());
        return new Result(s.plan.op(), s.ledger.failures.isEmpty(), outcomes, s.ledger.skipped, s.rollback.rolledBack,
            s.ledger.failures, s.clock.timings(), Ledger.sum(counts), s.ledger.residues, s.ledger.notApplied, s.ledger.resent,
            s.ledger.resendSkipped, s.env.clock().instant());
    }

    private Outcome outcome(PluginId id) {
        if (!s.hooked) return s.ledger.skipped.stream().anyMatch(skip -> skip.id().equals(id)) ? Outcome.SKIPPED : Outcome.UNTOUCHED;
        if (!s.rollback.ran) return s.downed.contains(id) || s.loadedNow.contains(id) ? Outcome.DONE : Outcome.UNTOUCHED;
        return s.rollback.outcome(id);
    }
}
