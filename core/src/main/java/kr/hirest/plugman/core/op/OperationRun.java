package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One operation that holds the slot: the bundles of its plan, one after the other (an {@code all} plan has several),
 * and the one result of all of them. It begins on the main thread with the check of the whole plan (contract K22) and
 * the stamps of every chosen jar; the slot is released after the last POST and before TRACK.
 *
 * <p>However it ends (last bundle, refusal, shutdown, a break inside core), it ends exactly once: {@code ended} guards
 * that, never the public future, which a caller may complete or cancel at any time.
 */
final class OperationRun {
    private final OperationEnv env;
    private final Operations owner;
    private final Plan plan;
    private final CompletableFuture<Result> future;
    private final List<Plan> bundles;
    private final String[] expected;
    private final List<Result> results = new ArrayList<>();
    private final List<Runnable> tracks = new ArrayList<>();
    private final AtomicBoolean ended = new AtomicBoolean();
    private volatile BundleRun current;
    private volatile boolean cancelled;
    private volatile boolean stopped;
    private PlanStamps stamps;
    private Plan pendingRefusal;
    private int next;
    private boolean begun;
    private boolean aborted;

    OperationRun(OperationEnv env, Operations owner, Plan plan, CompletableFuture<Result> future) {
        this.env = env;
        this.owner = owner;
        this.plan = plan;
        this.future = future;
        bundles = plan.all() ? List.copyOf(env.split().apply(plan)) : List.of(plan);
        expected = new String[bundles.size()];
    }

    Plan plan() {
        return plan;
    }

    CompletableFuture<Result> future() {
        return future;
    }

    PendingCaptures captures() {
        return owner.captures();
    }

    /**
     * Any thread. Never throws: an operation that cannot get its first main task is refused.
     */
    void start() {
        try {
            env.platform().tasks().main(() -> guarded(this::begin));
        } catch (Throwable t) {
            end(Results.refused(env, plan.op(), plan, Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t)), owner.now()));
        }
    }

    /**
     * Any thread. Before SAVE the bundle that runs is refused at its next main task, also while a prepare hangs.
     */
    void cancel() {
        cancelled = true;
        var bundle = current;
        if (bundle != null) bundle.cancel();
    }

    boolean cancelled() {
        return cancelled;
    }

    boolean stopped() {
        return stopped;
    }

    /**
     * Shutdown of PlugManX has begun: no work that can wait is done any more.
     */
    boolean ownerStopping() {
        return owner.stopping();
    }

    boolean isAll() {
        return plan.all();
    }

    // ---- what a bundle asks for ----

    Plan fingerprintPlan(BundleRun bundle) {
        return bundle.index() == 0 ? plan : bundle.plan();
    }

    String expectedFingerprint(BundleRun bundle) {
        return bundle.index() == 0 ? plan.fingerprint() : expected[bundle.index()];
    }

    // ---- the run, on the main thread ----

    /**
     * The very start: the whole plan is checked before anything is prepared, and the stamps of all chosen jars are
     * taken for the GATE of every bundle.
     */
    private void begin() {
        if (begun || ended.get()) return;
        begun = true;
        Reason refusal;
        try {
            if (cancelled) {
                refusal = Reason.of(MessageKey.ERROR_CANCELLED);
            } else if (stopped || env.platform().stopping()) {
                refusal = Reason.of(MessageKey.ERROR_STOPPING);
            } else {
                var measured = env.fingerprintNow().apply(plan, plan.jars());
                refusal = measured != null && measured.equals(plan.fingerprint()) ? null : Reason.of(MessageKey.ERROR_PLAN_STALE);
            }
        } catch (Throwable t) {
            refusal = Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t));
        }
        if (refusal != null) {
            end(Results.refused(env, plan.op(), plan, refusal, owner.now()));
            return;
        }
        stamps = PlanStamps.take(plan);
        if (bundles.isEmpty()) finish();
        else startNext();
    }

    private void startNext() {
        var bundle = bundles.get(next);
        if (bundle.refusal().isPresent()) {
            next++;
            pendingRefusal = bundle;
            try {
                env.platform().tasks().main(() -> guarded(() -> refuseBundle(bundle)));
            } catch (Throwable t) {
                refuseBundle(bundle);
            }
            return;
        }
        var run = new BundleRun(env, this, bundle, next, stamps);
        current = run;
        next++;
        run.start();
    }

    /**
     * A plan that the planner already refused (it no longer knows the plan, or a bundle cannot run) never reaches PREPARE.
     * A stale, cancelled or stopping refusal ends the whole operation, any other skips this bundle. Runs once per bundle,
     * from its own main task or from shutdown.
     */
    private void refuseBundle(Plan bundle) {
        if (pendingRefusal != bundle) return;
        pendingRefusal = null;
        var reason = bundle.refusal().orElseThrow();
        var key = reason.key();
        bundleDone(null, Results.refused(env, plan.op(), bundle, reason, owner.now()), () -> {
        }, key == MessageKey.ERROR_PLAN_STALE || key == MessageKey.ERROR_CANCELLED || key == MessageKey.ERROR_STOPPING);
    }

    /**
     * Main thread, after POST of a bundle (or after a refusal). TRACK of the bundle is submitted before anything else
     * starts, so that the next PREPARE finds the capture it has to wait for.
     *
     * @param fatal the rest of the plan must not run (cancelled, stopping, or a stale whole plan)
     */
    void bundleDone(BundleRun bundle, Result result, Runnable track, boolean fatal) {
        results.add(result);
        tracks.add(owner.track(track));
        aborted |= fatal;
        if (next < bundles.size() && !aborted && !stopped) {
            measureRest();
            submitTracks();
            startNext();
        } else {
            finish();
        }
    }

    /**
     * Something broke outside the steps of a bundle: ends the operation with a result that says so, so that the slot
     * is never held for good. The engine gets its finish first, or the next operation would inherit the state of this one.
     */
    void broke(Throwable t) {
        var bundle = current;
        if (bundle != null && !ended.get()) {
            try {
                if (env.platform().tasks().onMain()) bundle.finishBroken();
                else env.platform().tasks().main(bundle::finishBroken);
            } catch (Throwable again) {
                t.addSuppressed(again);
            }
        }
        end(Results.failed(env, plan, Fault.text(t), owner.now()));
    }

    private void guarded(Runnable step) {
        try {
            step.run();
        } catch (Throwable t) {
            broke(t);
        }
    }

    private void finish() {
        Result result;
        try {
            result = Results.aggregate(env, plan, bundles, results, aborted);
        } catch (Throwable t) {
            result = Results.failed(env, plan, Fault.text(t), owner.now());
        }
        end(result);
    }

    /**
     * The one way out. TRACK is submitted first, then the slot is released (which may start the next operation), then
     * the result line and the future.
     */
    private void end(Result result) {
        if (!ended.compareAndSet(false, true)) return;
        try {
            submitTracks();
            owner.release(this);
        } catch (Throwable t) {
            env.console().accept(Reason.of(MessageKey.HOOK_FAILED, "finish", Fault.text(t)));
        } finally {
            owner.line(plan, result);
            future.complete(result);
        }
    }

    private void submitTracks() {
        for (var track : List.copyOf(tracks)) {
            tracks.remove(track);
            try {
                env.platform().tasks().async(track);
            } catch (Throwable t) {
                env.console().accept(Reason.of(MessageKey.HOOK_FAILED, "track", Fault.text(t)));
            }
        }
    }

    /**
     * Shutdown, on the main thread: ends what runs or waits for a task that will never come, and always completes the
     * future before it returns.
     */
    void shutdown() {
        stopped = true;
        if (ended.get()) return;
        try {
            if (pendingRefusal != null) refuseBundle(pendingRefusal);
            var bundle = current;
            if (bundle != null && !bundle.finished()) {
                bundle.stop();
                if (bundle.pumping()) return;
            }
        } catch (Throwable t) {
            broke(t);
        }
        if (ended.get()) return;
        if (results.isEmpty()) {
            end(Results.refused(env, plan.op(), plan, Reason.of(MessageKey.ERROR_STOPPING), owner.now()));
        } else {
            aborted = true;
            finish();
        }
    }

    /**
     * What the remaining bundles look like now, all from one listing. One that cannot be measured is stale at its GATE.
     */
    private void measureRest() {
        List<String> measured;
        try {
            measured = env.fingerprintNow().all(bundles.subList(next, bundles.size()), plan.jars());
        } catch (Throwable t) {
            measured = List.of();
        }
        for (var j = next; j < bundles.size(); j++) expected[j] = j - next < measured.size() ? measured.get(j - next) : null;
    }
}
