package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The engine gets the time before the main steps of every bundle, and what it does with it never changes the result. */
class WarmBeforeMainTest {
    private static final PluginId A = new PluginId("A");

    @TempDir
    Path root;
    private OpsFixture f;

    private void start() {
        f = new OpsFixture(root, FakePlugin.of("A"));
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    @Test
    void aReloadAsksOnceOffTheMainThread() throws Exception {
        start();
        f.capture("A");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(1, f.engine.warmCalls());
    }

    @Test
    void anUnloadHasNothingToPrepareAndAsksAllTheSame() throws Exception {
        start();
        var result = f.run(f.plan(Op.UNLOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(1, f.engine.warmCalls());
    }

    @Test
    void anEngineThatThrowsChangesNothingButTheConsole() throws Exception {
        start();
        f.capture("A");
        f.engine.warmFails(new IllegalStateException("cold"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.success());
        assertEquals(Map.of(A, Outcome.DONE), result.outcomes());
        assertEquals(1, f.engine.warmCalls());
        assertEquals(1, f.console.stream().filter(reason -> reason.key() == MessageKey.HOOK_FAILED).count());
        assertTrue(result.failures().isEmpty() && result.residues().isEmpty(), result.toString());
    }
}
