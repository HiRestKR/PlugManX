package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Core, the platform and the engine together, driven by commands as the console types them. */
class CoreOnProxyTest extends CoreRig {
    @Test
    void theWholeLifeOfAPlugin() throws Exception {
        EnginePlugins.jar(plugins, "target");
        EngineProbe.at("target.init", main -> EngineWorld.call(main, "command", "mine"));
        start(true);
        assertTrue(Files.exists(plugins.resolve("PlugManX/config.yml")));
        assertTrue(console.toString().contains("4.3.1"), console.toString());

        assertTrue(operation("load target").startsWith("PLUGMAN-RESULT op=load plugin=target ok=true rolledBack=false"), results.toString() + console);
        var first = main();
        assertEquals(plugins.resolve("target"), EngineWorld.field(first, "data"));
        type("list");
        EngineWorld.eventually("list: " + console, () -> console.getLast().contains("target"));

        assertTrue(operation("reload target").contains("op=reload plugin=target ok=true"), console.toString());
        assertNotSame(first, main());
        assertTrue(proxy.execute("mine"));

        assertTrue(operation("disable target").contains("ok=true"), console.toString());
        assertFalse(proxy.plugins.isLoaded("target"));
        assertEquals(PluginState.DISABLED, platform.plugin(TARGET).orElseThrow().state());
        assertTrue(operation("enable target").contains("op=enable plugin=target ok=true"), console.toString());
        assertTrue(proxy.plugins.isLoaded("target"));

        assertTrue(operation("unload target").contains("op=unload plugin=target ok=true"), console.toString());
        assertTrue(infos.find(TARGET).isEmpty());
        assertEquals(List.of(), notes);
    }

    @Test
    void aReloadThatFailsComesBackFromTheStoreAsItWas() throws Exception {
        EnginePlugins.jar(plugins, "target");
        var starts = new AtomicInteger();
        EngineProbe.at("target.init", main -> {
            if (starts.incrementAndGet() == 2) throw new IllegalStateException("no database");
            return EngineWorld.call(main, "command", "mine");
        });
        start(true);
        assertTrue(operation("load target").contains("ok=true"), console.toString());
        EngineWorld.eventually("the running jar is stored", () -> core.store().running(TARGET).isPresent());

        var line = operation("reload target");
        assertTrue(line.contains("ok=false rolledBack=true"), line + console);
        assertTrue(proxy.execute("mine"));
        EngineWorld.eventually("the cause is told: " + console, () -> console.toString().contains("no database"));
    }

    @Test
    void theProxyItselfIsProtectedAndFlagsThatDoNotExistAreSaidSo() throws Exception {
        start(true);
        assertTrue(operation("unload velocity").contains("ok=false"), results.toString());
        assertTrue(proxy.plugins.isLoaded("velocity"));
        EnginePlugins.jar(plugins, "target");
        assertTrue(operation("load target").contains("ok=true"), console.toString());
        type("reload target --data");
        EngineWorld.eventually("--data: " + console, () -> console.toString().contains("--data"));
    }

    @Test
    void withAClosedGateEveryOperationIsRefusedWithTheMember() throws Exception {
        EnginePlugins.jar(plugins, "target");
        start(false);
        EngineWorld.eventually("the start line", () -> console.toString().contains("a#b: field missing"));
        console.clear();
        assertTrue(operation("load target").contains("ok=false"), results.toString());
        EngineWorld.eventually("the refusal: " + console, () -> console.toString().contains("a#b: field missing"));
        assertFalse(proxy.plugins.isLoaded("target"));
        type("list");
        EngineWorld.eventually("list still works: " + console, () -> console.size() > 1);
    }

    @Test
    void theDebugSwitchOfTheConfigPrintsTheSteps() throws Exception {
        Files.createDirectories(plugins.resolve("plugmanvelocity"));
        Files.writeString(plugins.resolve("plugmanvelocity/config.yml"), "velocityReloadDebug: true\nversion: 6\n");
        EnginePlugins.jar(plugins, "target");
        start(true);
        assertTrue(operation("load target").contains("ok=true"), console.toString());
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        assertTrue(debugLines.stream().anyMatch(line -> line.matches("\\[CLEAN/commands] target \\d+[.]\\d ms")), debugLines.toString());
        assertTrue(debugLines.stream().anyMatch(line -> line.startsWith("[LOAD] target ")), debugLines.toString());
    }

    @Test
    void theOldConfigIsImportedOnce() throws Exception {
        Files.createDirectories(plugins.resolve("plugmanvelocity"));
        Files.writeString(plugins.resolve("plugmanvelocity/config.yml"), "ignored-plugins: [ Keepme ]\nversion: 6\n");
        start(true);
        assertTrue(core.config().values().ignoredPlugins().contains(new PluginId("keepme")), core.config().values().ignoredPlugins().toString());
        assertTrue(Files.exists(plugins.resolve("PlugManX/config.yml")));
    }

    @Test
    void afterTheEndCommandsAreAnsweredAndNothingRuns() throws Exception {
        EnginePlugins.jar(plugins, "target");
        start(true);
        stopping.set(true);
        assertTrue(tasks.asMain(core::close, Duration.ofSeconds(5)));
        console.clear();
        type("load target");
        assertEquals(1, console.size());
        assertFalse(proxy.plugins.isLoaded("target"));
    }
}
