package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.report.ReportText;
import kr.hirest.plugman.core.report.ReportTotals;
import kr.hirest.plugman.core.wire.Launcher;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * What an operation says when it is over: one result line (for {@code all} also the summary), then only what there is to
 * say. An operation that touched nothing has just its refusal. Any thread.
 */
public final class ResultLines {
    private static final JoinConfiguration COMMA = JoinConfiguration.separator(Component.text(", "));
    private static final Set<Step> DOWN_STEPS = EnumSet.of(Step.DISABLE, Step.CLEAN, Step.VERIFY_CLEAN);

    private static final int FEW = 10;

    private final Messages messages;
    private final Function<Path, String> shown;

    public ResultLines(Messages messages, Function<Path, String> shown) {
        this.messages = messages;
        this.shown = shown;
    }

    /**
     * @param versions the versions that run now
     * @param seconds  how long the operation took, for the summary
     */
    public List<Component> of(Plan plan, Result result, Map<PluginId, String> versions, String seconds) {
        var lines = new ArrayList<Component>();
        var touched = Launcher.touched(result);
        if (plan.all()) all(plan, result, seconds, touched, lines);
        else if (touched) single(plan, result, versions, lines);
        var mainLine = List.copyOf(lines);
        if (touched && !plan.all()) names(lines, MessageKey.OP_WITH, PlanText.members(plan).stream().filter(id -> !plan.targets().contains(id)).toList());
        skips(result).forEach((id, skip) -> lines.add(messages.get(MessageKey.OP_SKIPPED, id.name(), skip.reason())));
        for (var finding : result.notApplied())
            lines.add(messages.get(MessageKey.OP_NOT_APPLIED, finding.plugin().name(), messages.name(finding.feature())));
        result.failures().forEach(failure -> failure(result, failure, lines));
        if (touched) {
            var main = mainLine.isEmpty() ? null : mainLine.getFirst();
            if (!namesRestored(main, plan, result)) names(lines, MessageKey.OP_RESTORED, with(result, Outcome.RESTORED));
            if (!namesDown(main, plan, result)) names(lines, MessageKey.OP_DOWN, with(result, Outcome.DOWN));
            names(lines, MessageKey.OP_STUCK, with(result, Outcome.STUCK));
            tail(result, lines);
        }
        return lines;
    }

    // ---- the result line ----

    private void single(Plan plan, Result result, Map<PluginId, String> versions, List<Component> lines) {
        var done = plan.targets().stream().allMatch(id -> result.outcomes().get(id) == Outcome.DONE);
        var name = Names.join(plan.targets());
        if (done && loads(plan.op())) {
            for (var id : plan.targets()) lines.add(messages.get(doneKey(plan.op()), id.name(), versions.getOrDefault(id, "")));
        } else if (done) {
            lines.add(messages.get(doneKey(plan.op()), name));
        } else if (reloads(plan.op()) && triedRollback(result) && !with(result, Outcome.DOWN).isEmpty()) {
            lines.add(rollbackFailed(plan, result));
        } else if (reloads(plan.op()) && result.rolledBack() && result.failures().stream().noneMatch(f -> DOWN_STEPS.contains(f.step()))) {
            lines.add(messages.get(MessageKey.RELOAD_ROLLED_BACK, name));
        } else {
            lines.add(messages.get(key(plan.op(), "FAILED"), name));
        }
    }

    /**
     * A plugin that is down after a failure in QUIET or PLAN was given up, by a stop or a defect, without a way back. (A
     * rollback that fails carries the step the engine failed at, so ROLLBACK itself is no sign.)
     */
    private static boolean triedRollback(Result result) {
        return result.failures().stream().noneMatch(failure -> failure.step() == Step.QUIET || failure.step() == Step.PLAN);
    }

    /**
     * When most came back, the line must not say that nothing did.
     */
    private Component rollbackFailed(Plan plan, Result result) {
        var restored = with(result, Outcome.RESTORED);
        var down = with(result, Outcome.DOWN);
        if (!restored.isEmpty()) return messages.get(MessageKey.RELOAD_ROLLBACK_PARTLY, few(restored), few(down));
        return messages.get(MessageKey.RELOAD_ROLLBACK_FAILED, Names.join(plan.targets()), Names.join(down));
    }

    /**
     * A long list is counted; the lines below name everybody then.
     */
    private Object few(List<PluginId> ids) {
        if (ids.size() <= FEW) return Names.join(ids);
        return messages.get(MessageKey.OP_NAMES, Names.join(ids.subList(0, FEW)), ids.size() - FEW);
    }

    /**
     * Whether the result line names every plugin that came back.
     */
    public boolean namesRestored(Component line, Plan plan, Result result) {
        var restored = with(result, Outcome.RESTORED);
        return !restored.isEmpty() && restored.size() <= FEW && rollbackFailed(plan, result).equals(line);
    }

    /**
     * Whether the result line names every plugin that is down.
     */
    public boolean namesDown(Component line, Plan plan, Result result) {
        var shortened = !with(result, Outcome.RESTORED).isEmpty() && with(result, Outcome.DOWN).size() > FEW;
        return !shortened && rollbackFailed(plan, result).equals(line);
    }

    private void all(Plan plan, Result result, String seconds, boolean touched, List<Component> lines) {
        var done = with(result, Outcome.DONE);
        var skipped = skips(result).keySet();
        var failed = result.outcomes().entrySet().stream()
            .filter(entry -> entry.getValue() != Outcome.DONE && entry.getValue() != Outcome.SKIPPED && !skipped.contains(entry.getKey()))
            .map(Map.Entry::getKey).toList();
        if (touched && !failed.isEmpty()) lines.add(messages.get(key(plan.op(), "ALL_FAILED"), Names.join(failed)));
        else if (failed.isEmpty() && !done.isEmpty() && result.success()) lines.add(messages.get(key(plan.op(), "ALL")));
        lines.add(messages.get(key(plan.op(), "SUMMARY"), done.size(), failed.size(), skipped.size(), seconds));
    }

    private static MessageKey key(Op op, String suffix) {
        return MessageKey.valueOf(op.name() + "_" + suffix);
    }

    private static MessageKey doneKey(Op op) {
        return switch (op) {
            case LOAD -> MessageKey.LOAD_LOADED;
            case UNLOAD -> MessageKey.UNLOAD_UNLOADED;
            case RELOAD -> MessageKey.RELOAD_RELOADED;
            case RESTART -> MessageKey.RESTART_RESTARTED;
            case ENABLE -> MessageKey.ENABLE_ENABLED;
            case DISABLE -> MessageKey.DISABLE_DISABLED;
        };
    }

    private static boolean reloads(Op op) {
        return op == Op.RELOAD || op == Op.RESTART;
    }

    private static boolean loads(Op op) {
        return op == Op.LOAD || reloads(op);
    }

    // ---- details ----

    /**
     * A refusal has no step worth showing; a step of the operation as a whole names the operation.
     */
    private void failure(Result result, Failure failure, List<Component> lines) {
        var whole = failure.id().equals(PluginId.OPERATION);
        if (failure.step() == Step.PLAN) lines.add(messages.get(MessageKey.OP_REFUSED, failure.message()));
        else if (failure.step() == Step.DATA) lines.add(messages.get(MessageKey.OP_DATA_FAILED, failure.message()));
        else lines.add(messages.get(MessageKey.OP_FAILED_AT, whole ? messages.name(result.op()) : failure.id().name(),
                messages.name(failure.step()), failure.message()));
        failure.residues().forEach(residue -> lines.add(messages.get(MessageKey.OP_RESIDUE, residue)));
        failure.crashDump().ifPresent(dump -> lines.add(messages.get(MessageKey.OP_CRASH_DUMP, shown.apply(dump))));
    }

    private void tail(Result result, List<Component> lines) {
        if (!result.cleaned().isEmpty())
            lines.add(messages.get(MessageKey.OP_CLEANED, Component.join(COMMA, result.cleaned().stream().map(messages::name).toList())));
        if (result.resent() > 0 || result.resendSkipped() > 0)
            lines.add(messages.get(MessageKey.OP_RESENT, result.resent(), result.resendSkipped()));
        ReportText.otherResidues(result).forEach(residue -> lines.add(messages.get(MessageKey.OP_RESIDUE, residue)));
        var totals = ReportTotals.of(result.timings());
        lines.add(messages.get(MessageKey.OP_TIME, ReportTotals.ms(totals.ownMainNanos()), ReportTotals.ms(totals.pluginNanos())));
        if (totals.slow()) lines.add(messages.get(MessageKey.OP_SLOW, ReportTotals.ms(totals.ownMainNanos())));
    }

    private void names(List<Component> lines, MessageKey key, Collection<PluginId> ids) {
        if (!ids.isEmpty()) lines.add(messages.get(key, Names.join(ids)));
    }

    private static List<PluginId> with(Result result, Outcome outcome) {
        return result.outcomes().entrySet().stream().filter(entry -> entry.getValue() == outcome).map(Map.Entry::getKey).toList();
    }

    /**
     * Each plugin once: the plan's skips come again with the bundles.
     */
    private static Map<PluginId, Skip> skips(Result result) {
        var skips = new LinkedHashMap<PluginId, Skip>();
        result.skipped().forEach(skip -> skips.putIfAbsent(skip.id(), skip));
        return skips;
    }
}
