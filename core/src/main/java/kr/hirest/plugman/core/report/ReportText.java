package kr.hirest.plugman.core.report;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.StepTiming;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * A report as Korean lines: the same lines go to the sender in one piece and, without colours, into the file.
 * Any thread; the messages are read when a line is made.
 *
 * <p>Only what a message needs is printed. A file is shown relative to the server folder (outside it, by its name
 * alone), and a step that belongs to no plugin is shown without a plugin name. {@link Messages} keeps every
 * argument on one line, so no text can add a line of its own.
 */
public final class ReportText {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final JoinConfiguration COMMA = JoinConfiguration.separator(Component.text(", "));

    private final Messages messages;
    private final ZoneId zone;
    private final Path serverFolder;

    public ReportText(Messages messages, ZoneId zone, Path serverFolder) {
        this.messages = messages;
        this.zone = zone;
        this.serverFolder = serverFolder.toAbsolutePath().normalize();
    }

    /**
     * The whole report. A step above 50 ms of own main time has its own line; the total is checked the same way.
     */
    public List<Component> lines(Report report) {
        var lines = new ArrayList<Component>();
        var result = report.result();
        lines.add(get(MessageKey.REPORT_HEADER, messages.name(result.op()), report.subject(),
            TIME.format(result.at().atZone(zone))));
        lines.add(get(result.success() ? MessageKey.REPORT_SUCCESS : MessageKey.REPORT_FAILURE));
        if (result.rolledBack()) lines.add(get(MessageKey.REPORT_ROLLED_BACK));
        result.outcomes().forEach((id, outcome) ->
            lines.add(get(MessageKey.REPORT_OUTCOME, id.name(), messages.name(outcome))));
        plan(report.plan(), lines);
        outcomeDetails(report, lines);
        steps(report, lines);
        var totals = report.totals();
        lines.add(get(MessageKey.OP_TIME, ReportTotals.ms(totals.ownMainNanos()), ReportTotals.ms(totals.pluginNanos())));
        if (totals.slow()) lines.add(get(MessageKey.OP_SLOW, ReportTotals.ms(totals.ownMainNanos())));
        leaks(report.leaks(), lines);
        return lines;
    }

    /**
     * The text of the file: no colours, {@code \n} line ends, a line end after the last line.
     */
    public String plain(Report report) {
        var serializer = PlainTextComponentSerializer.plainText();
        return lines(report).stream().map(serializer::serialize).collect(Collectors.joining("\n", "", "\n"));
    }

    private Component get(MessageKey key, Object... args) {
        return messages.get(key, args);
    }

    private void plan(Plan plan, List<Component> lines) {
        if (!plan.unloadOrder().isEmpty()) lines.add(get(MessageKey.DRYRUN_DOWN, names(plan.unloadOrder())));
        if (!plan.loadOrder().isEmpty()) lines.add(get(MessageKey.DRYRUN_UP, names(plan.loadOrder())));
        for (var finding : plan.findings()) {
            lines.add(get(MessageKey.REPORT_FINDING, finding.plugin().name(), messages.name(finding.feature()),
                messages.name(finding.support()), finding.evidence()));
        }
        for (var risk : plan.risks()) lines.add(get(MessageKey.DRYRUN_RISK, risk));
        plan.refusal().ifPresent(reason -> lines.add(get(MessageKey.DRYRUN_REFUSED, reason)));
    }

    /**
     * The residues of the result without those that stand with a failure: the operation counts the latter in both places.
     */
    public static List<String> otherResidues(Result result) {
        var others = new ArrayList<>(result.residues());
        for (var failure : result.failures()) failure.residues().forEach(others::remove);
        return others;
    }

    private void outcomeDetails(Report report, List<Component> lines) {
        var result = report.result();
        for (var skip : result.skipped()) lines.add(get(MessageKey.OP_SKIPPED, skip.id().name(), skip.reason()));
        for (var finding : result.notApplied())
            lines.add(get(MessageKey.OP_NOT_APPLIED, finding.plugin().name(), messages.name(finding.feature())));
        for (var failure : result.failures()) {
            lines.add(get(MessageKey.OP_FAILED_AT, failure.id().name(), messages.name(failure.step()), failure.message()));
            for (var residue : failure.residues()) lines.add(get(MessageKey.OP_RESIDUE, residue));
            failure.crashDump().ifPresent(dump -> lines.add(get(MessageKey.OP_CRASH_DUMP, shown(dump))));
        }
        for (var residue : otherResidues(result)) lines.add(get(MessageKey.OP_RESIDUE, residue));
        if (!result.cleaned().isEmpty()) {
            var counts = result.cleaned().stream().map(count -> messages.name(count)).toList();
            lines.add(get(MessageKey.OP_CLEANED, Component.join(COMMA, counts)));
        }
        if (result.resent() > 0 || result.resendSkipped() > 0)
            lines.add(get(MessageKey.OP_RESENT, result.resent(), result.resendSkipped()));
    }

    /**
     * Own main time of a single step above 50 ms has the slow line instead of the plain one. A step of the operation
     * as a whole names the operation where a plugin would stand, except on its plain line, which has no plugin slot.
     */
    private void steps(Report report, List<Component> lines) {
        var operation = messages.name(report.result().op());
        for (var timing : report.result().timings()) {
            var step = messages.name(timing.step());
            var whole = timing.id().equals(PluginId.OPERATION);
            Object owner = whole ? operation : timing.id().name();
            var main = ReportTotals.ms(timing.mainNanos());
            if (timing.pluginCode()) lines.add(get(MessageKey.REPORT_STEP_PLUGIN, step, owner, main));
            else if (ReportTotals.slow(timing.mainNanos())) lines.add(get(MessageKey.REPORT_STEP_SLOW, step, owner, main));
            else if (whole) lines.add(get(MessageKey.REPORT_STEP_OP, step, main));
            else lines.add(get(MessageKey.REPORT_STEP, step, owner, main));
            if (timing.asyncNanos() > 0)
                lines.add(get(MessageKey.REPORT_STEP_ASYNC, step, owner, ReportTotals.ms(timing.asyncNanos())));
            if (timing.waitNanos() > 0)
                lines.add(get(MessageKey.REPORT_STEP_WAIT, step, owner, ReportTotals.ms(timing.waitNanos())));
        }
    }

    private void leaks(List<LeakNote> notes, List<Component> lines) {
        if (notes.isEmpty()) return;
        lines.add(get(MessageKey.REPORT_LEAKS_HEADER));
        for (var note : notes) {
            var plugin = note.id().name();
            lines.add(switch (note.verdict()) {
                case COLLECTED -> get(MessageKey.REPORT_LEAK_COLLECTED, plugin, note.version(), note.seconds());
                case WAITING -> get(MessageKey.REPORT_LEAK_WAITING, plugin, note.version(), note.seconds());
                case SUSPECT -> get(MessageKey.REPORT_LEAK_SUSPECT, plugin, note.version());
            });
            for (var holder : note.holders())
                lines.add(get(holder.certain() ? MessageKey.REPORT_HOLDER : MessageKey.REPORT_HOLDER_MAYBE, holder.where(), holder.detail()));
        }
    }

    /**
     * Relative to the server folder, with {@code /}. A file outside it shows its name only, so no path of the machine
     * ends up in a report that people copy into a chat.
     */
    private String shown(Path file) {
        var path = file.normalize();
        if (!path.isAbsolute()) return path.startsWith("..") ? name(path) : Report.slash(path);
        return path.startsWith(serverFolder) && !path.equals(serverFolder) ? Report.slash(serverFolder.relativize(path)) : name(path);
    }

    private static String name(Path path) {
        return path.getFileName() == null ? "" : path.getFileName().toString();
    }

    private static String names(List<PluginId> ids) {
        return ids.stream().map(PluginId::name).collect(Collectors.joining(", "));
    }
}
