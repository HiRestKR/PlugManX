package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.op.Operations;
import kr.hirest.plugman.core.report.Report;
import kr.hirest.plugman.core.report.ReportJson;
import kr.hirest.plugman.core.report.ReportText;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Does once, for an operation that never was, what every operation does with texts and reports, so that the first real
 * one finds it ready. The report goes to a temporary file that is deleted again, and is known to nobody. Off the main
 * thread.
 */
final class Rehearsal {
    /** No plugin can have this name. */
    private static final PluginId NOBODY = new PluginId("*warm-up*");

    private Rehearsal() {
    }

    /**
     * @throws IOException when the temporary file cannot be written
     */
    static void run(Messages messages, ReportText text) throws IOException {
        for (var key : MessageKey.values()) {
            var args = new Object[key.argCount()];
            Arrays.fill(args, "");
            messages.plain(key, args);
            messages.line(key, args);
        }
        var plan = new Plan(Op.RELOAD, List.of(NOBODY), false, new OpOptions(false, false, DependentsMode.LINKED), List.of(NOBODY), List.of(NOBODY),
            Map.of(), List.of(), List.of(), List.of(), Optional.empty(), "");
        var result = new Result(Op.RELOAD, true, Map.of(NOBODY, Outcome.values()[0]), List.of(), false, List.of(), Operations.rehearsedTimings(NOBODY),
            List.of(new CleanCount("commands", 1)), List.of(), List.of(), 0, 0, Instant.EPOCH);
        var report = new Report("warm-up", plan, result, List.of());
        var file = Files.createTempFile("plugman", ".tmp");
        try {
            Files.writeString(file, ReportJson.write(report) + text.plain(report));
            text.lines(report);
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
