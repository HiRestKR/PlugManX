package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A split plan that the planner already refused never reaches PREPARE.
 */
class SplitRefusalTest {
    @TempDir
    Path root;
    private OpsFixture f;

    @BeforeEach
    void setUp() {
        f = new OpsFixture(root, FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("C"));
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private static Plan refused(Op op, Reason reason) {
        return new Plan(op, List.of(), false, OpsFixture.PLAIN, List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
            Optional.of(reason), "fp");
    }

    @Test
    void aStaleSplitRefusesTheWholeOperationBeforeAnythingIsPrepared() throws Exception {
        f.split = plan -> List.of(refused(Op.RELOAD, Reason.of(MessageKey.ERROR_PLAN_STALE)));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B", "C"));
        assertFalse(result.success());
        assertEquals(1, result.failures().size());
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(new PluginId("A")));
        assertEquals(List.of(), f.platform.log().lines("prepare", "unload", "load", "before"));
        assertFalse(f.ops.busy());
    }

    @Test
    void aRefusedBundleInTheMiddleIsSkippedAndTheOthersRun() throws Exception {
        f.split = plan -> List.of(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), "A"),
            refused(Op.RELOAD, Reason.of(MessageKey.REFUSED_NOT_FOUND, "B")),
            f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), "C"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "B", "C"));
        assertFalse(result.success());
        assertEquals(Outcome.DONE, result.outcomes().get(new PluginId("A")));
        assertEquals(Outcome.DONE, result.outcomes().get(new PluginId("C")));
        assertEquals(1, result.failures().size());
        assertEquals(2, f.engine.finishes());
    }
}
