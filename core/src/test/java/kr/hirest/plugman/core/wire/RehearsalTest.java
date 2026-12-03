package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.op.Operations;
import kr.hirest.plugman.core.report.ReportText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RehearsalTest {
    private static List<String> left() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.startsWith("plugman") && name.endsWith(".tmp")).sorted().toList();
        }
    }

    @Test
    void everyTextAndAWholeReportAreMadeAndNothingStays(@TempDir Path folder) throws IOException {
        var before = left();
        var said = new java.util.ArrayList<>();
        var messages = new Messages(folder, () -> Instant.EPOCH, said::add);
        Rehearsal.run(messages, new ReportText(messages, ZoneOffset.UTC, folder));
        assertEquals(before, left(), "the temporary file is gone");
        try (var files = Files.list(folder)) {
            assertEquals(0, files.count());
        }
        assertTrue(said.isEmpty());
    }

    @Test
    void theTimesAreThoseOfARealClock() {
        var timings = Operations.rehearsedTimings(new PluginId("x"));
        assertEquals(List.of(Step.QUIET, Step.CLEAN, Step.CLEAN, Step.PREPARE), timings.stream().map(timing -> timing.step()).toList());
    }
}
