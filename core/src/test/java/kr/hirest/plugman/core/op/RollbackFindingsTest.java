package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Findings 8, 9, 19 and 20 of the C3 review: the paths of RESTORE and ROLLBACK that had no test.
 */
class RollbackFindingsTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final PluginId C = new PluginId("C");
    private static final PluginId X = new PluginId("X");

    @TempDir
    Path root;
    private OpsFixture f;

    private void start(FakePlugin... plugins) {
        f = new OpsFixture(root, plugins);
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    @Test
    void aDisableThatFailsEnablesTheDependentsThatWereAlreadyDisabled() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"));
        f.capture("A");
        f.capture("B");
        f.engine.failOn(Step.DISABLE, "A");
        var result = f.run(f.plan(Op.DISABLE, OpsFixture.PLAIN, "A", "B"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED, B, Outcome.RESTORED), result.outcomes());
        assertTrue(result.rolledBack());
        assertEquals(PluginState.ENABLED, f.platform.state("A"));
        assertEquals(PluginState.ENABLED, f.platform.state("B"));
        assertEquals(List.of("disable B", "disable A", "unload B", "load B 1.0"), f.platform.log().lines("disable", "unload", "load"));
    }

    @Test
    void theOldJarWaitsUntilTheNewInstanceWhoseLoadFailedIsQuiet() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var jars = Map.of(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0")));
        f.engine.failOn(Step.ENABLE, "A").version("2.0");
        f.engine.quiet("A", true, false, false, true);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A"));
        assertEquals(Map.of(A, Outcome.RESTORED), result.outcomes());
        assertEquals(List.of("quiet A", "load A 2.0", "quiet A", "quiet A", "quiet A", "load A 1.0"), f.platform.log().lines("quiet", "load"));
    }

    @Test
    void aNewInstanceThatAFailingUnloadRemovedIsNotStuckAndTheOldJarLoads() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"));
        f.capture("A");
        f.capture("B");
        var jars = new LinkedHashMap<PluginId, Path>();
        jars.put(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0")));
        jars.put(B, f.platform.installUpdate(FakePlugin.of("B").version("2.0").required("A")));
        f.engine.failOn(Step.LOAD, "B").version("2.0");
        f.engine.failOn(Step.CLEAN, "A").version("2.0").left(Left.REMOVED);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A", "B"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.RESTORED), result.outcomes());
        assertEquals("1.0", f.platform.version("A"));
        assertEquals("1.0", f.platform.version("B"));
    }

    @Test
    void aNewInstanceThatAFailingUnloadLeftListedIsRemovedAndTheOldJarLoads() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"));
        f.capture("A");
        f.capture("B");
        var jars = new LinkedHashMap<PluginId, Path>();
        jars.put(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0")));
        jars.put(B, f.platform.installUpdate(FakePlugin.of("B").version("2.0").required("A")));
        f.engine.failOn(Step.LOAD, "B").version("2.0");
        f.engine.failOn(Step.CLEAN, "A").version("2.0").left(Left.DISABLED_LISTED);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A", "B"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.RESTORED), result.outcomes());
        assertEquals("1.0", f.platform.version("A"));
    }

    @Test
    void aMemberThatWasDisabledAndIsGoneAfterTheRollbackIsNamedAndNothingCountsAsRolledBack() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.disabled(FakePlugin.of("X"));
        f.capture("A");
        f.engine.failOn(Step.LOAD, "A");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "X"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.RESTORED, X, Outcome.DOWN), result.outcomes());
        assertFalse(result.rolledBack(), "X is gone: the bundle is not as it was");
        assertTrue(result.failures().stream().anyMatch(failure -> failure.id().equals(X)), "no failure names X");
    }

    @Test
    void whenTheTargetCannotComeBackItsSoftDependentStaysUp() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("C").optional("A"));
        f.capture("C");
        f.engine.failOn(Step.LOAD, "C");
        var result = f.run(f.targets(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "C"), "A"));
        assertFalse(result.success());
        assertFalse(result.rolledBack());
        assertEquals(Map.of(A, Outcome.DOWN, C, Outcome.RESTORED), result.outcomes());
        assertEquals(List.of("C"), f.platform.order());
    }

    @Test
    void inAnAllPlanOnlyTheCulpritDecidesWhetherTheBundleStaysDown() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("C").optional("A"));
        f.capture("C");
        f.engine.failOn(Step.LOAD, "C");
        var bundle = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(), "A", "C");
        f.split = plan -> List.of(bundle);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, Map.of(), "A", "C"));
        assertEquals(Map.of(A, Outcome.DOWN, C, Outcome.RESTORED), result.outcomes());
    }
}
