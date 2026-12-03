package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.report.LeakNote;
import kr.hirest.plugman.core.report.LeakNotes;
import kr.hirest.plugman.core.report.Report;
import kr.hirest.plugman.core.report.Reports;
import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * report: {@code last [count]}, {@code leaks}, a plugin, or the id of a report.
 */
final class ReportCommands {
    private static final Pattern ID = Pattern.compile("\\d{8}-\\d{6}-\\d{3}");

    private final CommandEnv env;

    ReportCommands(CommandEnv env) {
        this.env = env;
    }

    void register(Map<Sub, Consumer<Call>> handlers) {
        handlers.put(Sub.REPORT, this::report);
    }

    private void report(Call call) {
        var words = call.args().words();
        var first = words.isEmpty() ? "last" : words.getFirst();
        if (first.equalsIgnoreCase("last") && words.size() <= 2) last(call, words);
        else if (first.equalsIgnoreCase("leaks") && words.size() == 1) leaks(call);
        else if (words.size() == 1 && ID.matcher(first).matches()) env.then(call.reply(), env.reports().byId(first), found -> {
            if (found.isPresent()) show(call, found.get());
            else call.reply().line(MessageKey.REPORT_UNKNOWN_ID, first);
        });
        else env.then(call.reply(), env.reports().byPlugin(new PluginId(call.args().text()), 1), found -> {
            if (found.isEmpty()) call.reply().line(MessageKey.REPORT_NONE);
            else show(call, found.getFirst());
        });
    }

    private void last(Call call, List<String> words) {
        var count = words.size() < 2 ? OptionalInt.of(1) : count(words.get(1));
        if (count.isEmpty()) {
            call.reply().line(env.usage(Sub.REPORT));
            return;
        }
        var reports = env.reports().last(count.getAsInt());
        if (reports.isEmpty()) call.reply().line(MessageKey.REPORT_NONE);
        else if (count.getAsInt() == 1) show(call, reports.getFirst());
        else reports.forEach(report -> call.reply().body(MessageKey.REPORT_ENTRY, report.id(),
                env.messages().name(report.result().op()), report.subject(), env.messages().get(state(report))));
    }

    private static MessageKey state(Report report) {
        if (report.result().rolledBack()) return MessageKey.REPORT_ROLLED_BACK;
        return report.result().success() ? MessageKey.REPORT_SUCCESS : MessageKey.REPORT_FAILURE;
    }

    /**
     * From 1 to what the memory keeps.
     */
    private static OptionalInt count(String word) {
        try {
            var count = Integer.parseInt(word);
            return count >= 1 && count <= Reports.MEMORY ? OptionalInt.of(count) : OptionalInt.empty();
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    private void show(Call call, Report report) {
        call.reply().body(env.reportText().lines(report));
    }

    /**
     * Probes first, so the holders are those of now.
     */
    private void leaks(Call call) {
        call.reply().body(MessageKey.REPORT_LEAKS_HEADER);
        env.then(call.reply(), env.leaks().probeNow(), entries -> {
            if (entries.isEmpty()) call.reply().body(MessageKey.REPORT_LEAK_NONE);
            LeakNotes.of(entries).forEach(note -> call.reply().body(lines(note)));
        });
    }

    private List<Component> lines(LeakNote note) {
        var messages = env.messages();
        var plugin = note.id().name();
        var lines = new ArrayList<Component>();
        lines.add(switch (note.verdict()) {
            case COLLECTED -> messages.get(MessageKey.REPORT_LEAK_COLLECTED, plugin, note.version(), note.seconds());
            case WAITING -> messages.get(MessageKey.REPORT_LEAK_WAITING, plugin, note.version(), note.seconds());
            case SUSPECT -> messages.get(MessageKey.REPORT_LEAK_SUSPECT, plugin, note.version());
        });
        for (var holder : note.holders())
            lines.add(messages.get(holder.certain() ? MessageKey.REPORT_HOLDER : MessageKey.REPORT_HOLDER_MAYBE, holder.where(), holder.detail()));
        return lines;
    }
}
