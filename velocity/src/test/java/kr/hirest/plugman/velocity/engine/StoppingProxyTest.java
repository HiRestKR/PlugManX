package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.velocity.platform.ProxyPhase;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loads that meet the end of the proxy: a plugin that missed the shutdown events is told, or is not started at all. */
class StoppingProxyTest extends EngineTest {
    private static List<String> ends() {
        return EngineProbe.trace().stream().filter(line -> line.endsWith("hutdown")).toList();
    }

    @Test
    void nothingIsLoadedWhileTheProxyStops() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        var before = world.snapshot();
        var prepared = world.engine.prepare(jar, EngineWorld.PLAIN).get();
        for (var phase : List.of(ProxyPhase.PRE_SHUTDOWN, ProxyPhase.SHUTDOWN)) {
            world.phase = phase;
            var again = phase == ProxyPhase.PRE_SHUTDOWN ? prepared : world.engine.prepare(jar, EngineWorld.PLAIN).get();
            var thrown = assertThrows(EngineException.class, () -> world.onEngine(() -> world.engine.load(again, EngineWorld.PLAIN, new RecordedScopes())));
            assertEquals(Step.LOAD, thrown.step());
            assertEquals(Left.REMOVED, thrown.left());
            assertThrows(IllegalStateException.class, () -> world.engine.discard(again), "the jar is used up");
        }
        assertEquals(before, world.snapshot());
        assertEquals(List.of(), EngineProbe.trace());
        Files.delete(jar);
    }

    @Test
    void aPluginThatWentLiveInTimeIsToldByTheProxyAlone() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        assertEquals(List.of(), ends());
    }

    @Test
    void aPluginThatMissedThePreShutdownEventGetsIt() throws Exception {
        EngineProbe.at("target.ctor", main -> world.phase = ProxyPhase.PRE_SHUTDOWN);
        world.up(EnginePlugins.jar(dir, "target"));
        assertEquals(List.of("target.preShutdown"), ends(), "the shutdown event is still to come from the proxy");
        assertTrue(EngineProbe.trace().indexOf("target.init") < EngineProbe.trace().indexOf("target.preShutdown"));
    }

    @Test
    void aPluginThatMissedBothGetsBoth() throws Exception {
        EngineProbe.at("target.init", main -> world.phase = ProxyPhase.SHUTDOWN);
        world.up(EnginePlugins.jar(dir, "target"));
        assertEquals(List.of("target.preShutdown", "target.shutdown"), ends());
    }

    @Test
    void aSlowInitThatEndsWhileTheProxyStopsIsToldToo() throws Exception {
        var go = new CountDownLatch(1);
        EngineProbe.at("target.init", main -> {
            go.await();
            return null;
        });
        world.up(EnginePlugins.jar(dir, "target"));
        assertFalse(EngineProbe.trace().contains("target.shutdown"));
        world.phase = ProxyPhase.SHUTDOWN;
        go.countDown();
        EngineWorld.eventually("told", () -> ends().equals(List.of("target.preShutdown", "target.shutdown")));
    }
}
