package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A reload that takes WorldGuard along (D8), from the plan to the end. */
class WorldGuardOpsTest {
    private static final PluginId WG = new PluginId("WorldGuard");
    private static final FakePlugin FLAGS = FakePlugin.of("F").required("Base").optional("WorldGuard")
        .finding(Feature.WORLDGUARD_FLAGS, Support.FORCE_ONLY, "FlagRegistry");
    private static final Set<String> ALL = Set.of("Base", "F", "WorldGuard", "User");

    @TempDir
    Path root;
    private OpsFixture f;

    @BeforeEach
    void setUp() throws Exception {
        f = new OpsFixture(root, FakePlugin.of("WorldGuard"), FakePlugin.of("Base"), FLAGS, FakePlugin.of("User").required("WorldGuard"));
        for (var name : ALL) f.capture(name);
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private Plan plan() throws Exception {
        return f.finish(f.planner.plan(Op.RELOAD, List.of(new PluginId("Base")), false, OpsFixture.PLAIN));
    }

    private List<String> calls() {
        return f.platform.log().lines("begin", "complete", "withdraw", "load");
    }

    @Test
    void worldGuardComesUpInTwoPhasesWithThePluginThatNeedsIt() throws Exception {
        var result = f.run(plan());
        assertTrue(result.success());
        assertEquals(ALL, Set.copyOf(f.platform.order()));
        var calls = calls();
        assertEquals(8, calls.size());
        assertTrue(calls.indexOf("begin F 1.0") < calls.indexOf("complete WorldGuard"), calls.toString());
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=Base ok=true rolledBack=false ms=0"), f.lines);
    }

    @Test
    void aFailureBringsAllOfThemBack() throws Exception {
        f.platform.installUpdate(FLAGS.version("2.0"));
        f.platform.installUpdate(FakePlugin.of("WorldGuard").version("2.0"));
        f.engine.failOn(Step.ENABLE, "F").version("2.0");
        var result = f.run(plan());
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        assertEquals(Set.of(Outcome.RESTORED), Set.copyOf(result.outcomes().values()));
        assertEquals(4, result.outcomes().size());
        for (var name : ALL) assertEquals("1.0", f.platform.version(name));
    }

    @Test
    void theUpdateOfWorldGuardIsInstalledAndComesBackWhenItRefuses() throws Exception {
        var update = f.platform.installUpdate(FakePlugin.of("WorldGuard").version("2.0"));
        f.platform.hooks().refuse("WorldGuard", Reason.of(MessageKey.UNLOAD_GENTLE_FAILED, "WorldGuard"));
        assertFalse(f.run(plan()).success());
        assertTrue(Files.exists(update), "nothing was touched, so the file is where it was");
        assertEquals("1.0", f.platform.version("WorldGuard"));
        assertEquals(List.of(), calls());
        f.platform.hooks().refuse("WorldGuard", null);
        assertTrue(f.run(plan()).success());
        assertFalse(Files.exists(update));
        assertEquals("2.0", f.platform.version("WorldGuard"));
    }

    @Test
    void aWorldGuardThatChangedSinceThePlanMakesItStale() throws Exception {
        var plan = plan();
        var jar = f.platform.pluginsDirectory().resolve("WorldGuard.jar");
        FakePlugin.of("WorldGuard").version("3.0").write(jar);
        Files.setLastModifiedTime(jar, FileTime.fromMillis(1));
        var result = f.run(plan);
        assertFalse(result.success());
        assertEquals(List.of(), calls());
        assertEquals(Outcome.UNTOUCHED, result.outcomes().get(WG));
    }
}
