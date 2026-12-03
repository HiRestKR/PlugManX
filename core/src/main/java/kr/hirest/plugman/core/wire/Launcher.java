package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.op.Operations;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.plan.Planner;
import kr.hirest.plugman.core.report.ReportRef;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * The one line of requests for operations. A request is planned when it reaches the head, so it sees what the one before
 * it left; then it is refused, gives its place back, or runs. At most 16 wait behind the head. Nothing is planned or
 * started before {@link #open}; what waits at {@link #close} is refused with error.stopping. Any thread; no lock is held
 * while anything outside is called.
 *
 * <p>{@link Operations#run} may still be called directly: such an operation waits in the queue of {@link Operations}
 * alone, so there is no deadlock, and it goes before every request that has not reached its run yet, because a request
 * is planned (again) only while no operation runs.
 */
public final class Launcher {
    /**
     * Who asks, and how to plan. Every method may be called on any thread.
     */
    public interface Request {
        /**
         * Makes a fresh plan. Called when no operation runs; again when one started in between.
         */
        CompletableFuture<Plan> plan();

        /**
         * A refused plan that names what was asked for; its result line is printed.
         */
        Plan refused(Reason reason);

        /**
         * Tells the plan, refused or not.
         *
         * @return false to give the place back without running it, as for a confirmation; ignored for a refused plan
         */
        boolean planned(Plan plan);
    }

    /**
     * @param ahead  operations and requests in front of this one
     * @param result of the operation, also of a refused one; cancelled when the request gave its place back. Cancelling it
     *               withdraws the request, or cancels the operation as {@link Operations#run} says
     * @param report completes after the result, when the report has its place; empty when there is none
     */
    public record Launch(int ahead, CompletableFuture<Result> result, CompletableFuture<Optional<ReportRef>> report) {
    }

    private final Planner planner;
    private final Previews previews;
    private final RequestQueue requests;

    Launcher(Operations operations, Planner planner, ReportLinks links, BooleanSupplier closed) {
        this.planner = planner;
        previews = new Previews(closed);
        requests = new RequestQueue(operations, links, closed);
    }

    // ---- plans ----

    /**
     * {@link Planner#plan}, in the order asked, after {@link #open}. A look only: it takes no place in the line.
     */
    public CompletableFuture<Plan> plan(Op op, Collection<PluginId> targets, boolean all, OpOptions options) {
        var asked = List.copyOf(targets);
        return previews.ask(() -> planner.plan(op, asked, all, options), () -> refused(op, asked, all, options, Reason.of(MessageKey.ERROR_STOPPING)));
    }

    /**
     * {@link Planner#planLoad}, as {@link #plan}.
     */
    public CompletableFuture<Plan> planLoad(String nameOrFile, OpOptions options) {
        return previews.ask(() -> planner.planLoad(nameOrFile, options),
            () -> refused(Op.LOAD, List.of(), false, options, Reason.of(MessageKey.ERROR_STOPPING)));
    }

    /**
     * A refused plan for a result line; nothing was planned.
     */
    public static Plan refused(Op op, Collection<PluginId> targets, boolean all, OpOptions options, Reason reason) {
        return new Plan(op, all ? List.of() : List.copyOf(targets), all, options, List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
            Optional.of(reason), "refused");
    }

    /**
     * Whether the plan needs the word {@code confirm}, see {@link PlanText#needsConfirm}.
     */
    public boolean needsConfirm(Plan plan) {
        return PlanText.needsConfirm(plan, planner::split);
    }

    // ---- requests ----

    /**
     * Takes a plan that was made already. It runs as it is when its turn comes, stale or not.
     */
    public Launch launch(Plan plan) {
        return submit(new MadePlan(plan));
    }

    public Launch submit(Request request) {
        return requests.submit(request);
    }

    /**
     * The running plugins are recorded: the line starts to move.
     */
    void open() {
        previews.open();
        requests.open();
    }

    /**
     * An operation may have ended, also one that others started.
     */
    void pump() {
        requests.pump();
    }

    /**
     * Refuses what has not started. Call it after {@link Operations#shutdown}, with {@code closed} set.
     */
    void close() {
        requests.close();
        previews.open();
    }

    /**
     * Whether an operation got past its refusals. One that did not has no TRACK and no report.
     */
    public static boolean touched(Result result) {
        var changed = EnumSet.of(Outcome.DONE, Outcome.RESTORED, Outcome.DOWN, Outcome.STUCK);
        return result.outcomes().values().stream().anyMatch(changed::contains)
            || result.failures().stream().anyMatch(failure -> failure.step() != Step.PLAN);
    }
}
