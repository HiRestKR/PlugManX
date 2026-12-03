package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The results that no bundle builds: a refusal, a break inside core, and the one result of an operation with several
 * bundles. No state; any thread.
 */
final class Results {
    private Results() {
    }

    /**
     * Nothing was touched.
     *
     * @param members the plan or bundle whose members and skips the result lists
     */
    static Result refused(OperationEnv env, Op op, Plan members, Reason reason, Instant at) {
        var failure = new Failure(Step.PLAN, PluginId.OPERATION, env.messages().plain(reason), List.of(), Optional.empty());
        return new Result(op, false, outcomes(members, Outcome.UNTOUCHED), members.skipped(), false, List.of(failure), List.<StepTiming>of(),
            List.of(), List.of(), List.of(), 0, 0, at);
    }

    /**
     * The operation broke inside core: nothing is known, so every member counts as down.
     */
    static Result failed(OperationEnv env, Plan plan, String cause, Instant at) {
        var failure = new Failure(Step.PLAN, PluginId.OPERATION, env.messages().plain(MessageKey.FAILURE_INTERNAL, "PlugManX", cause), List.of(),
            Optional.empty());
        return new Result(plan.op(), false, outcomes(plan, Outcome.DOWN), plan.skipped(), false, List.of(failure), List.<StepTiming>of(), List.of(),
            List.of(), List.of(), 0, 0, at);
    }

    /**
     * @param aborted the rest of the plan did not run (cancelled, stopping, or stale)
     */
    static Result aggregate(OperationEnv env, Plan plan, List<Plan> bundles, List<Result> results, boolean aborted) {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        var skipped = new LinkedHashSet<Skip>(plan.skipped());
        var failures = new ArrayList<Failure>();
        var timings = new ArrayList<StepTiming>();
        var cleaned = new ArrayList<CleanCount>();
        var residues = new ArrayList<String>();
        var notApplied = new ArrayList<FeatureFinding>();
        var success = true;
        var rolledBack = false;
        var resent = 0;
        var resendSkipped = 0;
        for (var r : results) {
            outcomes.putAll(r.outcomes());
            skipped.addAll(r.skipped());
            failures.addAll(r.failures());
            timings.addAll(r.timings());
            cleaned.addAll(r.cleaned());
            residues.addAll(r.residues());
            notApplied.addAll(r.notApplied());
            success &= r.success();
            rolledBack |= r.rolledBack();
            resent += r.resent();
            resendSkipped += r.resendSkipped();
        }
        if (aborted) outcomes(plan, Outcome.UNTOUCHED).forEach(outcomes::putIfAbsent);
        for (var j = results.size(); j < bundles.size(); j++) {
            outcomes(bundles.get(j), Outcome.UNTOUCHED).forEach(outcomes::putIfAbsent);
            success = false;
        }
        return new Result(plan.op(), success && !(aborted && failures.isEmpty()), outcomes, new ArrayList<>(skipped), rolledBack, failures,
            timings, Ledger.sum(cleaned), residues, notApplied, resent, resendSkipped, env.clock().instant());
    }

    private static Map<PluginId, Outcome> outcomes(Plan plan, Outcome all) {
        var outcomes = new LinkedHashMap<PluginId, Outcome>();
        plan.loadOrder().forEach(id -> outcomes.put(id, all));
        plan.unloadOrder().forEach(id -> outcomes.put(id, all));
        return outcomes;
    }
}
