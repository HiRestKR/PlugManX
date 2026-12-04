package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.command.ResultLines;
import kr.hirest.plugman.core.leak.LeakEntry;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.report.LeakNote;
import kr.hirest.plugman.core.report.LeakNotes;
import kr.hirest.plugman.core.report.Report;
import kr.hirest.plugman.core.report.ReportText;
import kr.hirest.plugman.core.report.ReportTotals;
import kr.hirest.plugman.core.wire.Launcher;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * How an operation ended. Main thread.
 */
final class ResultPage {
    private static final JoinConfiguration COMMA = JoinConfiguration.separator(Component.text(", "));
    /**
     * An unload this close to the end of an operation was one of its own.
     */
    private static final Duration NEAR = Duration.ofMinutes(1);
    /**
     * Step lines and their "more" line together; the screen has no room for the timing of every step.
     */
    private static final int MAX_STEP_LINES = 5;
    /**
     * The folder of PlugManX, as {@code CommandEnv.shown} puts it before the path of a report.
     */
    private static final Pattern DATA_FOLDER = Pattern.compile("^plugins/[^/]+/");

    private final CommandEnv env;
    private final UiDesk desk;
    private final ResultLines resultLines;

    ResultPage(CommandEnv env, UiDesk desk) {
        this.env = env;
        this.desk = desk;
        resultLines = new ResultLines(env.messages(), env::shown);
    }

    /**
     * @param file   how the report is named on the screen; empty when there is none
     * @param report its id, or empty
     */
    void show(UUID player, Plan plan, Result result, List<LeakNote> leaks, String file, String report) {
        var body = lines(plan, UiText.cut(result), leaks, file);
        show(player, body, new UiAction.Result(report, file));
    }

    void show(UUID player, Report report, String file) {
        show(player, report.plan(), report.result(), report.leaks(), file, report.id());
    }

    /**
     * The same texts again.
     */
    void again(UUID player, ResultScreen screen) {
        desk.show(player, serial -> new ResultScreen(serial, screen.title(), screen.body(), screen.grid(), screen.exit()));
    }

    private void show(UUID player, List<Component> body, UiAction refresh) {
        var messages = env.messages();
        var grid = List.of(UiButton.of(messages.get(MessageKey.GUI_REFRESH), refresh),
            UiButton.of(messages.get(MessageKey.GUI_TO_LIST), new UiAction.ToList()));
        desk.show(player, serial -> new ResultScreen(serial, messages.get(MessageKey.GUI_RESULT_TITLE), body, grid,
            UiButton.of(messages.get(MessageKey.GUI_CLOSE), new UiAction.Close())));
    }

    // ---- lines ----

    /**
     * The versions that run now, as the result line of a plan has them.
     */
    Map<PluginId, String> versions(Plan plan) {
        var versions = new LinkedHashMap<PluginId, String>();
        for (var id : plan.targets()) env.platform().plugin(id).ifPresent(info -> versions.put(id, UiText.cut(info.version())));
        return versions;
    }

    private List<Component> lines(Plan plan, Result result, List<LeakNote> leaks, String file) {
        var messages = env.messages();
        var touched = Launcher.touched(result);
        var lines = new ArrayList<Component>();
        var first = first(plan, result, touched);
        lines.add(first);
        if (touched && !plan.all()) names(lines, MessageKey.OP_WITH, PlanText.members(plan).stream().filter(id -> !plan.targets().contains(id)).toList());
        UiText.capped(messages, lines, skips(result), skip -> messages.get(MessageKey.OP_SKIPPED, UiText.cut(skip.id().name()), skip.reason()));
        UiText.capped(messages, lines, result.notApplied(), found ->
            messages.get(MessageKey.OP_NOT_APPLIED, UiText.cut(found.plugin().name()), messages.name(found.feature())));
        for (var failure : result.failures().stream().limit(UiText.MAX_LINES).toList()) failure(result, failure, first, lines);
        if (result.failures().size() > UiText.MAX_LINES) lines.add(messages.get(MessageKey.GUI_MORE, result.failures().size() - UiText.MAX_LINES));
        if (touched) touched(plan, result, first, lines);
        for (var note : leaks.isEmpty() ? leaksNow(plan, result) : leaks) lines.add(messages.get(MessageKey.GUI_RESULT_LEAK, leak(note)));
        if (!file.isEmpty()) lines.add(messages.get(MessageKey.GUI_RESULT_REPORT, DATA_FOLDER.matcher(file).replaceFirst("")));
        return lines;
    }

    /**
     * An operation that touched nothing starts with its refusal.
     */
    private Component first(Plan plan, Result result, boolean touched) {
        if (touched || plan.all()) return resultLines.of(plan, result, versions(plan), "-").getFirst();
        return result.failures().isEmpty() ? env.messages().get(MessageKey.REPORT_FAILURE)
            : env.messages().get(MessageKey.OP_REFUSED, result.failures().getFirst().message());
    }

    private void touched(Plan plan, Result result, Component first, List<Component> lines) {
        var messages = env.messages();
        if (!resultLines.namesRestored(first, plan, result)) names(lines, MessageKey.OP_RESTORED, with(result, Outcome.RESTORED));
        var down = with(result, Outcome.DOWN);
        // the line of a failed rollback names them already
        if (!resultLines.namesDown(first, plan, result)) names(lines, MessageKey.OP_DOWN, down);
        names(lines, MessageKey.OP_STUCK, with(result, Outcome.STUCK));
        var totals = ReportTotals.of(result.timings());
        lines.add(messages.get(totals.slow() ? MessageKey.GUI_RESULT_TIME_SLOW : MessageKey.GUI_RESULT_TIME,
            ReportTotals.ms(totals.ownMainNanos()), ReportTotals.ms(totals.pluginNanos())));
        steps(result, lines);
        if (!result.cleaned().isEmpty())
            lines.add(messages.get(MessageKey.OP_CLEANED, Component.join(COMMA, result.cleaned().stream().map(messages::name).toList())));
        if (result.resent() > 0 || result.resendSkipped() > 0)
            lines.add(messages.get(MessageKey.OP_RESENT, result.resent(), result.resendSkipped()));
        residues(lines, ReportText.otherResidues(result));
    }

    private void failure(Result result, Failure failure, Component first, List<Component> lines) {
        var messages = env.messages();
        var owner = failure.id().equals(PluginId.OPERATION) ? messages.name(result.op()) : UiText.cut(failure.id().name());
        var line = failure.step() == Step.PLAN ? messages.get(MessageKey.OP_REFUSED, failure.message())
            : failure.step() == Step.DATA ? messages.get(MessageKey.OP_DATA_FAILED, failure.message())
            : messages.get(MessageKey.OP_FAILED_AT, owner, messages.name(failure.step()), failure.message());
        if (!line.equals(first)) lines.add(line);
        residues(lines, failure.residues());
        failure.crashDump().ifPresent(dump -> lines.add(messages.get(MessageKey.OP_CRASH_DUMP, env.shown(dump))));
    }

    private void residues(List<Component> lines, List<String> residues) {
        UiText.capped(env.messages(), lines, residues, residue -> env.messages().get(MessageKey.OP_RESIDUE, residue));
    }

    /**
     * The slowest steps first; a step that shows as 0.0 ms is left out. When there are more than fit, the last line says
     * how many are not shown (the report has them all).
     */
    private void steps(Result result, List<Component> lines) {
        var timed = result.timings().stream().filter(timing -> ReportTotals.tenths(timing.mainNanos()) > 0)
            .sorted(Comparator.comparingLong(StepTiming::mainNanos).reversed()).toList();
        var fit = timed.size() <= MAX_STEP_LINES ? timed.size() : MAX_STEP_LINES - 1;
        timed.stream().limit(fit).forEach(timing -> lines.add(step(result, timing)));
        if (timed.size() > fit) lines.add(env.messages().get(MessageKey.GUI_MORE, timed.size() - fit));
    }

    private Component step(Result result, StepTiming timing) {
        var messages = env.messages();
        var step = messages.name(timing.step());
        var owner = timing.id().equals(PluginId.OPERATION) ? messages.name(result.op()) : UiText.cut(timing.id().name());
        var main = ReportTotals.ms(timing.mainNanos());
        var key = timing.pluginCode() ? MessageKey.GUI_RESULT_STEP_PLUGIN
            : ReportTotals.slow(timing.mainNanos()) ? MessageKey.GUI_RESULT_STEP_SLOW : MessageKey.GUI_RESULT_STEP;
        return messages.get(key, step, owner, main);
    }

    /**
     * The newest watch of each plugin the operation took down, until the report has its verdicts.
     */
    private List<LeakNote> leaksNow(Plan plan, Result result) {
        var newest = new LinkedHashMap<PluginId, LeakEntry>();
        for (var entry : env.leaks().entries()) {
            var near = Duration.between(entry.unloadedAt(), result.at()).abs().compareTo(NEAR) <= 0;
            if (near && plan.unloadOrder().contains(entry.plugin())) newest.putIfAbsent(entry.plugin(), entry);
        }
        return LeakNotes.of(List.copyOf(newest.values()));
    }

    private Component leak(LeakNote note) {
        var name = UiText.cut(note.id().name());
        var version = UiText.cut(note.version());
        return switch (note.verdict()) {
            case COLLECTED -> env.messages().get(MessageKey.REPORT_LEAK_COLLECTED, name, version, note.seconds());
            case WAITING -> env.messages().get(MessageKey.REPORT_LEAK_WAITING, name, version, note.seconds());
            case SUSPECT -> env.messages().get(MessageKey.REPORT_LEAK_SUSPECT, name, version);
        };
    }

    private void names(List<Component> lines, MessageKey key, Collection<PluginId> ids) {
        if (!ids.isEmpty()) lines.add(env.messages().get(key, UiText.names(ids)));
    }

    private static List<PluginId> with(Result result, Outcome outcome) {
        return result.outcomes().entrySet().stream().filter(entry -> entry.getValue() == outcome).map(Map.Entry::getKey).toList();
    }

    private static Collection<Skip> skips(Result result) {
        var skips = new LinkedHashMap<PluginId, Skip>();
        result.skipped().forEach(skip -> skips.putIfAbsent(skip.id(), skip));
        return skips.values();
    }
}
