package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RollbackTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final PluginId C = new PluginId("C");

    @TempDir
    Path root;
    private OpsFixture f;

    @BeforeEach
    void setUp() {
        f = new OpsFixture(root, FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("B"));
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private Map<PluginId, Path> updates() {
        var jars = new LinkedHashMap<PluginId, Path>();
        jars.put(A, f.platform.installUpdate(FakePlugin.of("A").version("2.0")));
        jars.put(B, f.platform.installUpdate(FakePlugin.of("B").version("2.0").required("A")));
        jars.put(C, f.platform.installUpdate(FakePlugin.of("C").version("2.0").required("B")));
        return jars;
    }

    private void captureAll() throws Exception {
        for (var name : List.of("A", "B", "C")) f.capture(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "B", "C"})
    void aLoadThatFailsBringsTheWholeBundleBackWithTheOldJars(String failing) throws Exception {
        captureAll();
        f.engine.failOn(Step.LOAD, failing).version("2.0");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), "A", "B", "C"));
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.RESTORED, C, Outcome.RESTORED), result.outcomes());
        assertEquals(failing, result.failures().getFirst().id().name());
        assertEquals(Step.LOAD, result.failures().getFirst().step());
        for (var name : List.of("A", "B", "C")) {
            assertEquals("1.0", f.platform.version(name));
            assertTrue(f.platform.jar(name).startsWith(f.platform.dataDirectory().resolve("jars")), "loaded from the store");
        }
        assertEquals(1, f.engine.finishes());
        assertEquals(List.of("rolledBack A", "rolledBack B", "rolledBack C"),
            f.state.calls.stream().filter(s -> s.startsWith("rolledBack")).toList());
    }

    @ParameterizedTest
    @ValueSource(strings = {"A", "B", "C"})
    void anUnloadThatFailsPutsBackWhatWentDown(String failing) throws Exception {
        captureAll();
        f.engine.failOn(Step.DISABLE, failing);
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B", "C"));
        assertFalse(result.success());
        var down = List.of("C", "B", "A").subList(0, List.of("C", "B", "A").indexOf(failing));
        for (var name : List.of("A", "B", "C")) {
            var expected = down.contains(name) ? Outcome.RESTORED : Outcome.UNTOUCHED;
            assertEquals(expected, result.outcomes().get(new PluginId(name)), name);
        }
        assertEquals(!down.isEmpty(), result.rolledBack());
        assertEquals(failing, result.failures().getFirst().id().name());
    }

    @Test
    void whenTheChangedPluginCannotComeBackOnlyItAndWhoRequiresItStayDown() throws Exception {
        captureAll();
        f.engine.failOn(Step.LOAD, "B").always();
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), "A", "B", "C"));
        assertFalse(result.success());
        assertFalse(result.rolledBack());
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.DOWN, C, Outcome.DOWN), result.outcomes());
        assertEquals(List.of("A"), f.platform.order());
        assertEquals(f.messages.plain(kr.hirest.plugman.core.model.MessageKey.FAILURE_DEPENDENCY_DOWN, "C", "B"), result.failures().getLast().message());
        assertTrue(f.state.calls.contains("rolledBack B"), "told before the old version loads: " + f.state.calls);
    }

    @Test
    void aMemberWithoutAStoredJarStaysDownAndTakesItsDependentsWithIt() throws Exception {
        f.capture("A");
        f.capture("C");
        f.engine.failOn(Step.LOAD, "A").version("2.0");
        var result = f.run(f.targets(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), "A", "B", "C"), "A"));
        assertFalse(result.success());
        assertFalse(result.rolledBack());
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.DOWN, C, Outcome.DOWN), result.outcomes());
        assertEquals(List.of("A"), f.platform.order());
        assertTrue(result.failures().size() >= 3);
    }

    @Test
    void aServerThatStopsWhileAPluginIsNotQuietLoadsNothingAndEndsTheBundle() throws Exception {
        f.engine.neverQuiet("A");
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        f.until(() -> f.platform.log().lines("quiet").size() == 2);
        assertTrue(f.ops.busy());
        f.platform.stopping(true);
        f.tasks.callMain(() -> {
            f.ops.shutdown();
            return null;
        });
        f.tasks.runUntilIdle();
        Result result = future.get();
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
        assertEquals(1, f.engine.finishes());
        assertFalse(f.ops.busy());
        assertEquals(1, f.reports.size());
    }

    @Test
    void allRunsOneBundleAfterTheOtherAndALostBundleDoesNotStopTheOthers() throws Exception {
        var d = FakePlugin.of("D");
        var e = FakePlugin.of("E");
        var g = FakePlugin.of("G");
        var f2 = new OpsFixture(root.resolve("two"), d, e, g);
        try {
            for (var name : List.of("D", "E", "G")) f2.capture(name);
            var jars = new LinkedHashMap<PluginId, Path>();
            for (var plugin : List.of(d, e, g)) jars.put(plugin.id(), f2.platform.installUpdate(plugin.version("2.0")));
            var all = f2.plan(Op.RELOAD, OpsFixture.PLAIN, true, jars, "D", "E", "G");
            f2.split = plan -> plan.loadOrder().stream().map(id -> f2.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, id.name())).toList();
            f2.engine.failOn(Step.LOAD, "E").version("2.0");
            var result = f2.run(all);
            assertFalse(result.success());
            assertTrue(result.rolledBack());
            assertEquals(Map.of(d.id(), Outcome.DONE, e.id(), Outcome.RESTORED, g.id(), Outcome.DONE), result.outcomes());
            assertEquals(3, f2.engine.finishes());
            assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=all ok=false rolledBack=true ms=0"), f2.lines);
            assertEquals("2.0", f2.platform.version("D"));
            assertEquals("1.0", f2.platform.version("E"));
            assertEquals("2.0", f2.platform.version("G"));
        } finally {
            f2.close();
            f2.platform.assertClean();
        }
    }
}
