package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.velocity.testkit.Collect;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every point at which a load can fail leaves the proxy as it was, and the class loader closed and collectable. */
class LoadFailureTest extends EngineTest {
    private RecordedScopes scopes;

    /** Loads a jar that must fail, checks that nothing is left, and returns the exception. */
    private EngineException fails(Path jar, Step step, String text) throws Exception {
        var before = world.snapshot();
        var prepared = world.prepare(jar);
        scopes = new RecordedScopes();
        var thrown = assertThrows(EngineException.class, () -> world.load(prepared, scopes));
        assertEquals(before, world.snapshot());
        assertEquals(step, thrown.step());
        assertEquals(Left.REMOVED, thrown.left());
        assertTrue(thrown.getMessage().contains(text), thrown.getMessage());
        assertEquals(List.of(), thrown.residues());
        assertEquals(1, thrown.ticket().orElseThrow().loaders().size());
        assertEquals(List.of(), thrown.ticket().orElseThrow().cleaned(), "K6: a failed load counts in the recorder only");
        assertThrows(IllegalStateException.class, prepared::take);
        Files.delete(jar);
        assertEquals(List.of(), world.finish().counts());
        return thrown;
    }

    private static WeakReference<ClassLoader> loader(EngineException thrown) {
        return thrown.ticket().orElseThrow().loaders().getFirst();
    }

    private static Object useEverything(Object main) throws Exception {
        for (var op : List.of("repeat", "listen", "fireOwn", "shutdownHandler")) EngineWorld.call(main, op);
        EngineWorld.call(main, "command", "mine");
        return EngineWorld.call(main, "nobody", "mine2");
    }

    @Test
    void aTakenNameOrAMissingDependency() throws Exception {
        world.load(EnginePlugins.jar(dir, "first.jar", "first", EnginePlugins.MAIN, ",\"provides\":[\"one\"]"));
        world.finish();
        fails(EnginePlugins.jar(dir, "a.jar", "first", EnginePlugins.MAIN, ""), Step.LOAD, "failure.name-taken[first]");
        fails(EnginePlugins.jar(dir, "b.jar", "one", EnginePlugins.MAIN, ""), Step.LOAD, "failure.name-taken[one]");
        fails(EnginePlugins.jar(dir, "c.jar", "third", EnginePlugins.MAIN, ",\"provides\":[\"velocity\"]"), Step.LOAD, "failure.name-taken[velocity]");
        fails(EnginePlugins.jar(dir, "d.jar", "fourth", EnginePlugins.MAIN, ",\"dependencies\":[{\"id\":\"gone\"}]"), Step.LOAD, "failure.missing-dependency[fourth, gone]");
        assertEquals(List.of("first.ctor", "first.init", "first.bound"), EngineProbe.trace(), "no code of the others ran");
    }

    @Test
    void aMainClassThatCannotBeLoaded() throws Exception {
        fails(EnginePlugins.jar(dir, "a.jar", "target", EnginePlugins.BROKEN, ""), Step.LOAD, "ep/Missing");
    }

    @Test
    void aMainClassWhoseListenersCannotBeRead() throws Exception {
        fails(EnginePlugins.jar(dir, "a.jar", "target", EnginePlugins.BAD_LISTENER, ""), Step.LOAD, "ep/Missing");
    }

    @Test
    void aConstructorThatThrows() throws Exception {
        EngineProbe.at("target.ctor", main -> {
            EngineWorld.call(main, "command", "mine");
            EngineWorld.call(main, "nobody", "mine2");
            EngineWorld.call(main, "listenContainer");
            throw new IllegalArgumentException("no config");
        });
        var thrown = fails(EnginePlugins.jar(dir, "target"), Step.LOAD, "no config");

        assertFalse(EngineProbe.trace().contains("target.shutdown"), "it never got its init");
        assertTrue(thrown.getCause() instanceof PlainCause, "a copy, not the exception of the plugin");
        assertEquals(1, scopes.cleaned.get("listeners"));
        assertEquals(2, scopes.cleaned.get("commands"));
    }

    @Test
    void anInitThatThrows() throws Exception {
        EngineProbe.at("target.init", main -> {
            useEverything(main);
            throw new IllegalStateException("no database");
        });
        fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "no database");

        var ends = EngineProbe.trace().stream().filter(line -> line.endsWith("hutdown")).toList();
        assertEquals("target.preShutdown", ends.getFirst());
        assertEquals(Set.of("target.preShutdown", "target.shutdown", "target.ownShutdown"), Set.copyOf(ends));
        assertEquals(3, ends.size(), ends.toString());
        assertEquals(1, scopes.cleaned.get("tasks"));
        assertTrue(scopes.cleaned.get("listeners") >= 2, scopes.cleaned.toString());
    }

    @Test
    void aFailureAfterThePluginWentLiveTellsItToStopOnce() throws Exception {
        var before = world.snapshot();
        var prepared = world.prepare(EnginePlugins.jar(dir, "target"));
        assertThrows(EngineException.class, () -> world.load(prepared, new RecordedScopes() {
            @Override
            public kr.hirest.plugman.core.platform.Scope enter(Step s, kr.hirest.plugman.core.model.PluginId id) {
                if (s == Step.COMMANDS) throw new IllegalStateException("no clock");
                return super.enter(s, id);
            }
        }));
        assertEquals(before, world.snapshot());
        assertEquals(List.of("target.preShutdown", "target.shutdown"), EngineProbe.trace().stream().filter(line -> line.endsWith("hutdown")).toList());
    }

    @Test
    void anInitErrorOrAnInitTaskThatFails() throws Exception {
        EngineProbe.at("target.init", main -> {
            throw new NoClassDefFoundError("gone/Type");
        });
        fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "gone/Type");
        EngineProbe.reset();
        EngineProbe.at("target.initTask", main -> EventTask.async(() -> {
            throw new IllegalStateException("in the task");
        }));
        fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "in the task");
        EngineProbe.reset();
        EngineProbe.at("target.initTask", main -> EventTask.withContinuation(continuation ->
            new Thread(() -> continuation.resumeWithException(new IllegalStateException("from a thread"))).start()));
        fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "from a thread");
    }

    @Test
    void aFailedLoadGivesBackWhatItTookFromOthersAndFromTheProxy() throws Exception {
        var commands = world.proxy.commands;
        commands.register(commands.metaBuilder("builtin").plugin(world.proxy.virtual).build(), (SimpleCommand) invocation -> {
        });
        commands.register(commands.metaBuilder("builtin2").plugin(world.proxy.virtual).build(), (SimpleCommand) invocation -> {
        });
        EngineProbe.at("other.init", main -> EngineWorld.call(main, "command", "taken"));
        world.load(EnginePlugins.jar(dir, "other"));
        world.finish();
        EngineProbe.at("target.init", main -> {
            for (var alias : List.of("builtin", "taken")) EngineWorld.call(main, "command", alias);
            world.proxy.commands.unregister("builtin2");
            throw new IllegalStateException("no");
        });
        fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "no");
        assertTrue(world.proxy.execute("taken"));
        assertTrue(EngineProbe.trace().contains("other.ran"));
    }

    @Test
    void aPermissionFunctionGivenBeforeTheFailureIsTakenBack() throws Exception {
        try (var fake = new FakePlayers()) {
            var player = fake.player(PermissionFunction.ALWAYS_FALSE);
            world.proxy.players.add(player);
            EngineProbe.at("target.init", main -> {
                world.proxy.internals.players().setPermissionFunction(player, (PermissionFunction) main.getClass().getMethod("function").invoke(main));
                throw new IllegalStateException("no");
            });
            fails(EnginePlugins.jar(dir, "target"), Step.ENABLE, "no");
            assertSame(ClassLoader.getSystemClassLoader(), world.proxy.internals.players().permissionFunction(player).getClass().getClassLoader());
        }
    }

    private WeakReference<ClassLoader> failAt(String point) throws Exception {
        EngineProbe.reset();
        EngineProbe.at(point, main -> {
            if (point.endsWith("init")) useEverything(main);
            else EngineWorld.call(main, "command", "mine");
            throw new IllegalStateException("no");
        });
        return loader(fails(EnginePlugins.jar(dir, "target"), point.endsWith("init") ? Step.ENABLE : Step.LOAD, "no"));
    }

    @Test
    void theLoaderOfAFailedLoadIsCollected() throws Exception {
        var first = failAt("target.ctor");
        var second = failAt("target.init");
        EngineProbe.reset();
        world.letLatePassesEnd();
        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), first, second), "ctor: " + first.get() + ", init: " + second.get());
    }
}
