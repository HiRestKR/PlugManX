package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The lines of {@code paperReloadDebug}: what they say, when they come, and that they cost nothing while they are off. */
class StepTraceTest {
    private static final PluginId ID = new PluginId("Target");

    private final List<Reason> out = new ArrayList<>();
    private boolean on = true;
    private long now;
    private final StepTrace trace = new StepTrace(() -> on, () -> now, out::add);
    private final EngineRig rig = new EngineRig();

    private List<String> texts() {
        return out.stream().map(line -> {
            assertEquals(MessageKey.DEBUG_STEP, line.key());
            return String.join(" ", line.args().stream().map(String::valueOf).toList());
        }).toList();
    }

    private void spend(long micros) {
        now += micros * 1000;
    }

    @Test
    void aPartIsItsOwnTimeWithoutThePartsAndThePluginCodeInsideIt() {
        var rec = trace.watch(rig);
        try (var outer = trace.enter(Step.ENABLE, "enable", ID)) {
            spend(1000);
            try (var inner = trace.enter(Step.CLEAN, "tasks", ID)) {
                spend(200);
            }
            try (var code = rec.pluginCode(Step.ENABLE, ID)) {
                spend(5000);
                try (var nested = trace.enter(Step.LOAD, "x", ID)) {
                    spend(30);
                }
            }
            spend(1);
        }
        try (var whole = trace.enter(Step.FINISH, "", PluginId.OPERATION)) {
            spend(7);
        }
        assertTrue(out.isEmpty(), "nothing is written while something is timed");
        trace.flush(rig);
        assertTrue(out.isEmpty());
        rig.tick();
        assertEquals(List.of("CLEAN/tasks Target 0.200", "LOAD/x Target 0.030", "ENABLE/enable Target 1.001", "FINISH  0.007"), texts());
        assertTrue(rig.balanced(), "the recorder gets its scopes as well");
        trace.flush(rig);
        assertTrue(rig.queued.isEmpty(), "nothing left to print");
    }

    @Test
    void whileItIsOffNothingIsMadeAndTheRecorderIsTheSame() {
        on = false;
        assertSame(rig, trace.watch(rig));
        assertSame(trace.enter(Step.LOAD, "a", ID), trace.enter(Step.CLEAN, "b", ID));
        trace.enter(Step.LOAD, "a", ID).close();
        trace.async(Step.PREPARE, ID, 5);
        trace.flush(rig);
        assertTrue(out.isEmpty() && rig.queued.isEmpty());
        var asked = new AtomicInteger();
        var counting = new StepTrace(() -> asked.incrementAndGet() < 0, () -> {
            throw new AssertionError("no clock is read");
        }, out::add);
        counting.enter(Step.CLEAN, "ui", ID).close();
        assertEquals(1, asked.get());
    }

    @Test
    void whatRunsElsewhereIsSaidAtOnce() {
        trace.async(Step.PREPARE, ID, 1_500_000);
        assertEquals(List.of("PREPARE Target 1.500"), texts());
    }

    @Test
    void whenNoTaskIsTakenAnyMoreTheLinesComeNow() {
        trace.enter(Step.CLEAN, "ui", ID).close();
        rig.tasksClosed = true;
        trace.flush(rig);
        assertEquals(1, out.size());
    }

    @Test
    void aScopeThatIsClosedTwiceOrOutOfOrderCountsOnce() {
        var outer = trace.enter(Step.LOAD, "outer", ID);
        var inner = trace.enter(Step.LOAD, "inner", ID);
        spend(10);
        outer.close();
        outer.close();
        inner.close();
        trace.flush(rig);
        rig.tick();
        assertEquals(2, out.size());
    }

    @Test
    void aWholeReloadNamesEveryPart(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        rig.trace = trace;
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        engine.load(rig.prepared(folder), LoadRig.options(false), rig.load);
        engine.finishOperation(rig);
        while (!rig.queued.isEmpty()) rig.tick();
        rig.closeJars();
        var said = texts().stream().map(line -> line.substring(0, line.indexOf(' '))).toList();
        for (var part : List.of("CLEAN/begin", "CLEAN/ui", "DISABLE", "CLEAN/permissions", "CLEAN/plugin-list", "CLEAN/loaders", "VERIFY_CLEAN", "LOAD/marks",
            "LOAD/providers", "LOAD/instance", "LOAD/on-load", "LOAD/permissions", "ENABLE/enable", "COMMANDS/commands-plugin", "COMMANDS/precedence",
            "ENABLE/server-load", "FINISH/recipes", "FINISH/commands", "FINISH/resend", "FINISH/ledger", "FINISH/tasks", "FINISH/hidden-entities")) {
            assertTrue(said.contains(part), part + " is not in " + said);
        }
        assertTrue(rig.balanced());
        assertFalse(said.contains("ENABLE"));
    }

    @Test
    void theLinesOfALoadThatTookNothingDownComeToo(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        rig.trace = trace;
        var engine = rig.engine();
        engine.load(rig.prepared(folder), LoadRig.options(false), rig.load);
        engine.finishOperation(rig);
        while (!rig.queued.isEmpty()) rig.tick();
        rig.closeJars();
        assertTrue(texts().stream().anyMatch(line -> line.startsWith("LOAD/marks ")), texts().toString());
    }
}
