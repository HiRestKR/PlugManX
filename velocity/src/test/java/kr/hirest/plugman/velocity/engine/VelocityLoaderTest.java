package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A load that succeeds: order, injection, the init window of B6, the aliases of B4, the timeouts of B11. */
class VelocityLoaderTest extends EngineTest {
    private SimpleCommand command() {
        return invocation -> {
        };
    }

    @Test
    void thePluginIsLoadedInTheOrderOfAStart() throws Exception {
        var scopes = new RecordedScopes();
        EngineProbe.at("target.ctor", main -> {
            assertTrue(world.proxy.plugins.getPlugin("target").isEmpty(), "not registered yet, as at start");
            assertTrue(Thread.currentThread().getName().startsWith("target - Task Executor"), Thread.currentThread().getName());
            return null;
        });
        var prepared = world.prepare(EnginePlugins.jar(dir, "target"));
        var loaded = world.load(prepared, scopes);

        assertEquals(List.of("target.ctor", "target.init", "target.bound"), EngineProbe.trace());
        assertEquals(new PluginId("target"), loaded.id());
        assertEquals(List.of(), loaded.displaced());
        assertEquals(List.of("LOAD target", "code LOAD target", "ENABLE target", "code ENABLE target", "code ENABLE target", "COMMANDS target"), scopes.lines);
        assertEquals(world.plugins.resolve("target"), EngineWorld.field(world.main("target"), "data"));
        assertSame(world.container("target"), EngineWorld.field(world.main("target"), "container"));
        assertSame(world.container("target"), world.proxy.plugins.fromInstance(world.main("target")).orElseThrow());
        assertEquals(List.of("target"), world.fireChain());
        assertTrue(scopes.cleaned.isEmpty());
        assertEquals(List.of(), world.notes);
    }

    @Test
    void requiredPluginsAreSeenByTheirProvidedNamesToo() throws Exception {
        world.load(EnginePlugins.jar(dir, "lib.jar", "lib", EnginePlugins.MAIN, ",\"provides\":[\"library\"]"));
        world.load(EnginePlugins.jar(dir, "user.jar", "user", EnginePlugins.MAIN, ",\"dependencies\":[{\"id\":\"library\"},{\"id\":\"nothere\",\"optional\":true}]"));
        assertTrue(world.proxy.plugins.isLoaded("user"));
    }

    @Test
    void theMainInstanceHearsNothingButTheInitWhileItInitialises() throws Exception {
        var during = new AtomicReference<List<String>>();
        EngineProbe.at("target.ctor", main -> EngineWorld.call(main, "listenContainer"));
        EngineProbe.at("target.init", main -> {
            EngineWorld.call(main, "listen");
            during.set(world.proxy.events.fire(new ChainEvent()).get(60, TimeUnit.SECONDS).trace);
            return null;
        });
        world.load(EnginePlugins.jar(dir, "target"));

        assertEquals(List.of("target:container", "target:extra"), during.get().stream().sorted().toList());
        assertEquals(List.of("target", "target:container", "target:extra"), world.fireChain().stream().sorted().toList());
        assertEquals(1, EngineProbe.trace().stream().filter("target.init"::equals).count());
    }

    @Test
    void otherPluginsGetNoSecondInit() throws Exception {
        world.load(EnginePlugins.jar(dir, "other"));
        world.load(EnginePlugins.jar(dir, "target"));
        assertEquals(1, EngineProbe.trace().stream().filter("other.init"::equals).count());
        assertEquals(1, EngineProbe.trace().stream().filter("other.bound"::equals).count());
    }

    @Test
    void anAliasOfAnotherLivePluginStaysWithItsOwner() throws Exception {
        EngineProbe.at("other.init", main -> {
            EngineWorld.call(main, "command", "taken");
            return EngineWorld.call(main, "nobody", "taken2");
        });
        world.load(EnginePlugins.jar(dir, "other"));
        var before = world.snapshot();
        EngineProbe.at("target.init", main -> {
            EngineWorld.call(main, "command", "taken");
            EngineWorld.call(main, "command", "taken2");
            return EngineWorld.call(main, "command", "mine");
        });
        var loaded = world.load(EnginePlugins.jar(dir, "target"));

        assertEquals(List.of(new CleanCount("displaced-labels", 2)), loaded.displaced());
        var after = world.snapshot();
        for (var alias : List.of("meta taken", "node taken", "meta taken2", "node taken2")) assertEquals(before.get(alias), after.get(alias), alias);
        assertTrue(world.proxy.execute("taken"));
        assertTrue(world.proxy.execute("mine"));
        assertEquals(List.of("other.ran", "target.ran"), EngineProbe.trace().stream().filter(line -> line.endsWith(".ran")).toList());
    }

    @Test
    void anAliasThatIsTakenFromAnotherThreadAfterTheLoadComesBackWhenTheOperationFinishes() throws Exception {
        EngineProbe.at("other.init", main -> EngineWorld.call(main, "command", "taken"));
        world.load(EnginePlugins.jar(dir, "other"));
        var before = world.snapshot();
        world.load(EnginePlugins.jar(dir, "target"));
        CompletableFuture.runAsync(() -> {
            try {
                EngineWorld.call(world.main("target"), "command", "taken");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).get(60, TimeUnit.SECONDS);
        assertNotEquals(before.get("meta taken"), world.snapshot().get("meta taken"));

        assertEquals(List.of(new CleanCount("displaced-labels", 1)), world.finish().counts());
        assertEquals(before.get("meta taken"), world.snapshot().get("meta taken"));
        assertEquals(List.of(), world.finish().counts(), "the guards are gone with the operation");
    }

    @Test
    void commandsOfTheProxyAndOfNobodyAliveMayBeTakenOver() throws Exception {
        var commands = world.proxy.commands;
        commands.register(commands.metaBuilder("builtin").plugin(world.proxy.virtual).build(), command());
        EngineProbe.at("target.init", main -> EngineWorld.call(main, "command", "builtin"));
        var loaded = world.load(EnginePlugins.jar(dir, "target"));

        assertEquals(List.of(), loaded.displaced());
        assertSame(world.main("target"), commands.getCommandMeta("builtin").getPlugin());
    }

    @Test
    void anInitThatHangsLeavesThePluginLoadedAndFinishesLater() throws Exception {
        var go = new CountDownLatch(1);
        EngineProbe.at("other.init", main -> EngineWorld.call(main, "command", "taken"));
        world.load(EnginePlugins.jar(dir, "other"));
        var taken = world.snapshot().get("meta taken");
        EngineProbe.at("target.init", main -> {
            go.await();
            return EngineWorld.call(main, "command", "taken");
        });
        world.load(EnginePlugins.jar(dir, "target"));
        world.finish();

        assertTrue(world.proxy.plugins.isLoaded("target"));
        assertTrue(world.notes.toString().contains("engine.proxy.still-initialising"), world.notes.toString());
        assertEquals(List.of("other"), world.fireChain(), "the listeners wait for the init");
        go.countDown();
        EngineWorld.eventually("the plugin goes live", () -> world.fireChain().contains("target"));
        EngineWorld.eventually("the alias is given back", () -> taken.equals(world.snapshot().get("meta taken")));
        assertTrue(EngineProbe.trace().contains("target.bound"));
    }

    @Test
    void anInitThatHangsAndThenThrowsIsReportedAndStaysLoaded() throws Exception {
        var go = new CountDownLatch(1);
        EngineProbe.at("target.init", main -> {
            go.await();
            throw new IllegalStateException("too late");
        });
        world.load(EnginePlugins.jar(dir, "target"));
        go.countDown();

        EngineWorld.eventually("the error is reported", () -> world.notes.toString().contains("too late"));
        assertTrue(world.proxy.plugins.isLoaded("target"));
        assertEquals(List.of("target"), world.fireChain());
    }

    @Test
    void aSlowConstructorIsWaitedForAndReported() throws Exception {
        EngineProbe.at("target.ctor", main -> {
            EngineWorld.eventually("two reports", () -> world.notes.size() >= 2);
            return null;
        });
        world.load(EnginePlugins.jar(dir, "target"));

        assertTrue(world.notes.size() >= 2, world.notes.toString());
        assertTrue(world.proxy.plugins.isLoaded("target"));
    }

    @Test
    void playersAndTheConsoleGetTheFunctionsOfANewPermissionPluginOnTheirEventLoop() throws Exception {
        try (var fake = new FakePlayers()) {
            PermissionFunction old = PermissionFunction.ALWAYS_FALSE;
            var player = fake.player(old);
            world.proxy.players.add(player);
            EngineProbe.at("target.permission", main -> null);
            world.load(EnginePlugins.jar(dir, "target"));

            var players = world.proxy.internals.players();
            var loader = world.main("target").getClass().getClassLoader();
            EngineWorld.eventually("the write on the event loop", () -> players.permissionFunction(player).getClass().getClassLoader() == loader);
            assertEquals(1, fake.loopTasks());
            assertSame(loader, players.consolePermissionFunction(world.proxy.server.getConsoleCommandSource()).getClass().getClassLoader());
            assertEquals(2, EngineProbe.trace().stream().filter("target.permission"::equals).count());
        }
    }

    @Test
    void aPluginWithoutAProviderLeavesThePermissionsAlone() throws Exception {
        try (var fake = new FakePlayers()) {
            var player = fake.player(PermissionFunction.ALWAYS_FALSE);
            world.proxy.players.add(player);
            world.load(EnginePlugins.jar(dir, "target"));
            assertSame(PermissionFunction.ALWAYS_FALSE, world.proxy.internals.players().permissionFunction(player));
            assertEquals(0, fake.loopTasks());
        }
    }

    @Test
    void anExecutorThatThePluginClosedDoesNotKeepTheEventsAway() throws Exception {
        EngineProbe.at("target.init", main -> {
            ((java.util.concurrent.ExecutorService) EngineWorld.field(main, "pool")).shutdown();
            return null;
        });
        world.load(EnginePlugins.jar(dir, "target"));
        assertTrue(EngineProbe.trace().contains("target.bound"));
        assertFalse(world.notes.toString().contains("timeout"));
    }
}
