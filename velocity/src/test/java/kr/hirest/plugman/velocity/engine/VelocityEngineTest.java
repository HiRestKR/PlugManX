package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.velocity.testkit.Collect;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The engine as a whole: the disabled memory, quiet, the end of an operation, loaders that are collected. */
class VelocityEngineTest extends EngineTest {
    private static final PluginId TARGET = new PluginId("target");

    private boolean quiet() throws Exception {
        return world.onEngine(() -> world.engine.quiet(TARGET));
    }

    @Test
    void aDisabledPluginStaysListedAndIsEnabledByUnloadAndLoad() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        world.up(jar);
        var instance = new WeakReference<>(world.main("target"));
        var ticket = world.onEngine(() -> world.engine.disable(TARGET, new RecordedScopes()));
        assertEquals(1, ticket.loaders().size());
        var listed = world.infos.find(TARGET).orElseThrow();
        assertEquals(PluginState.DISABLED, listed.state());
        assertEquals(jar, listed.jar());
        var again = assertThrows(EngineException.class, () -> world.onEngine(() -> world.engine.disable(TARGET, new RecordedScopes())));
        assertEquals(Left.INTACT, again.left());
        assertTrue(again.getMessage().contains("engine.already-disabled"));

        var dead = world.down("target");
        assertEquals(List.of(), dead.loaders());
        assertEquals(List.of(), dead.cleaned());
        assertEquals(jar, dead.jar());
        assertTrue(world.infos.find(TARGET).isEmpty());
        world.up(jar);
        assertEquals(PluginState.ENABLED, world.infos.find(TARGET).orElseThrow().state());
        assertNotSame(instance.get(), world.main("target"));
        assertTrue(world.infos.loadedAt(TARGET).isAfter(java.time.Instant.EPOCH));
    }

    @Test
    void aLoadForgetsTheDisabledEntryOfItsId() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        world.up(jar);
        world.onEngine(() -> world.engine.disable(TARGET, new RecordedScopes()));
        world.up(jar);
        world.down("target");
        assertTrue(world.infos.find(TARGET).isEmpty(), "no DISABLED entry comes back");
    }

    @Test
    void aPluginIsNotQuietWhileAThreadIsInsideIt() throws Exception {
        assertTrue(quiet(), "a plugin nobody knows");
        world.up(EnginePlugins.jar(dir, "target"));
        assertTrue(quiet(), "a plugin that was not unloaded");
        var main = world.main("target");
        EngineWorld.call(main, "spin");
        var ticket = world.down("target");
        assertTrue(ticket.residues().toString().contains("own-thread-of-target"), ticket.residues().toString());
        assertFalse(quiet());
        EngineWorld.call(main, "stop");
        EngineWorld.eventually("quiet", this::quiet);
    }

    @Test
    void aPluginIsNotQuietWhileItsOldExecutorHasWork() throws Exception {
        var go = new java.util.concurrent.CountDownLatch(1);
        world.up(EnginePlugins.jar(dir, "target"));
        world.container("target").getExecutorService().execute(() -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        world.down("target");
        assertFalse(quiet());
        go.countDown();
        EngineWorld.eventually("quiet", this::quiet);
    }

    private int questionsIn300Millis() throws Exception {
        return world.onEngine(() -> {
            var asked = 0;
            for (var end = System.nanoTime() + 300_000_000L; System.nanoTime() < end; asked++) assertFalse(world.engine.quiet(TARGET));
            return asked;
        });
    }

    @Test
    void askingAgainAtOnceIsNoBusyLoop() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var main = world.main("target");
        EngineWorld.call(main, "spin");
        world.down("target");
        var byThread = questionsIn300Millis();
        EngineWorld.call(main, "stop");
        assertTrue(byThread <= 8, byThread + " questions");
        EngineWorld.eventually("quiet", this::quiet);

        var go = new java.util.concurrent.CountDownLatch(1);
        world.up(EnginePlugins.jar(dir, "target"));
        world.container("target").getExecutorService().execute(() -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        world.down("target");
        var byPool = questionsIn300Millis();
        go.countDown();
        assertTrue(byPool <= 8, byPool + " questions");
    }

    @Test
    void theEndOfAnOperationForgetsWhatIsNotQuiet() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var main = world.main("target");
        EngineWorld.call(main, "spin");
        world.down("target");
        assertFalse(quiet());
        world.end();
        assertTrue(quiet());
        EngineWorld.call(main, "stop");
    }

    @Test
    void theCommandListIsSentOncePerOperationAndOnlyWhenItChanged() throws Exception {
        world.end();
        world.up(EnginePlugins.jar(dir, "plain"));
        assertEquals(0, world.end().resendSkipped());
        assertEquals(List.of(), world.resends);
        try (var fake = new FakePlayers()) {
            world.proxy.players.add(fake.player(PermissionFunction.ALWAYS_FALSE));
            EngineProbe.at("target.init", main -> EngineWorld.call(main, "command", "mine"));
            world.up(EnginePlugins.jar(dir, "target"));
            world.down("target");
            assertEquals(List.of(), world.resends, "never in the middle");
            world.end();
            assertEquals(List.of(), world.resends, "the table is as it was");
            world.up(EnginePlugins.jar(dir, "target"));
            var report = world.end();
            assertEquals(1, report.resendSkipped());
            assertEquals(0, report.resent());
            assertEquals(List.of(1), world.resends);
            world.proxy.players.clear();
        }
        assertEquals(new CommandTrees.Sent(0, 0), CommandTrees.KEPT_BY_NOBODY.resend(world.proxy.server));
    }

    @Test
    void anAliasTakenFromAnotherThreadComesBackAtTheEndAndIsCounted() throws Exception {
        EngineProbe.at("other.init", main -> EngineWorld.call(main, "command", "taken"));
        world.up(EnginePlugins.jar(dir, "other"));
        world.end();
        world.up(EnginePlugins.jar(dir, "target"));
        EngineWorld.call(world.main("target"), "command", "taken");
        assertEquals(List.of(new CleanCount("displaced-labels", 1)), world.end().cleaned());
        assertSame(world.main("other"), world.proxy.commands.getCommandMeta("taken").getPlugin());
    }

    @Test
    void theCommandsOfAPluginThatLeavesInTheSameOperationDoNotComeBack() throws Exception {
        EngineProbe.at("other.init", main -> EngineWorld.call(main, "nobody", "taken"));
        world.up(EnginePlugins.jar(dir, "other"));
        world.end();
        world.up(EnginePlugins.jar(dir, "target"));
        var loader = EngineWorld.loaderOf(world.main("other"));
        world.down("other");
        EngineWorld.call(world.main("target"), "command", "taken");
        world.letLatePassesEnd();
        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), loader), "the guard of target holds the commands of other");
        world.end();
        assertSame(world.main("target"), world.proxy.commands.getCommandMeta("taken").getPlugin());
    }

    @Test
    void preparingFailsThroughTheFutureAndLeavesNothingOpen() throws Exception {
        var jar = Files.writeString(dir.resolve("x.jar"), "no jar");
        var thrown = assertThrows(ExecutionException.class, () -> world.engine.prepare(jar, EngineWorld.PLAIN).get());
        assertEquals(Step.PREPARE, ((EngineException) thrown.getCause()).step());
        var good = world.engine.prepare(EnginePlugins.jar(dir, "target"), EngineWorld.PLAIN).get();
        world.onEngine(() -> {
            world.engine.discard(good);
            return null;
        });
        assertThrows(IllegalStateException.class, () -> world.engine.discard(good));
        world.tasks.close(Duration.ofSeconds(1));
        var closed = assertThrows(ExecutionException.class, () -> world.engine.prepare(jar, EngineWorld.PLAIN).get());
        assertEquals(Left.INTACT, ((EngineException) closed.getCause()).left());
    }

    @Test
    void thereIsNoDataReload() {
        var thrown = assertThrows(ExecutionException.class, () -> world.engine.dataReload(new RecordedScopes()).get());
        var failure = (EngineException) thrown.getCause();
        assertEquals(Step.DATA, failure.step());
        assertEquals(Left.INTACT, failure.left());
    }

    @Test
    void theClassNamesFollowTheLoads() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        EngineWorld.eventually("captured", () -> world.index.names(TARGET).contains(EnginePlugins.MAIN));
        world.down("target");
        assertFalse(world.index.has(TARGET));
    }

    @Test
    void theCheapProbeSeesAListedLoaderAndNothingOfACollectedOne() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var probe = VelocityLeakProbe.cheapOnly(world.env.cleaners());
        var live = new kr.hirest.plugman.core.platform.UnloadTicket(TARGET, "1.0", dir, List.of(EngineWorld.loaderOf(world.main("target"))), List.of(), List.of());
        world.fireChain();
        var found = probe.cheap(live).toString();
        assertTrue(found.contains("class loader list of the proxy"), found);
        assertTrue(found.contains("event caches"), found);
        assertEquals(List.of(), probe.deep(live, Duration.ofSeconds(1)).get());
        var ticket = world.down("target");
        assertEquals(List.of(), probe.cheap(ticket));
        world.up(EnginePlugins.jar(dir, "again.jar", "target", EnginePlugins.MAIN, ""));
        world.container("target").getExecutorService().submit(() -> {
        }).get();
        assertEquals(List.of(), probe.cheap(ticket), "the threads of the new instance are its own");
    }

    @Test
    void theCheapProbeNamesTheThreadsOfTheOldLoader() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var reference = EngineWorld.loaderOf(world.main("target"));
        var ticket = new kr.hirest.plugman.core.platform.UnloadTicket(TARGET, "1.0", dir, List.of(reference), List.of(), List.of());
        var thread = new Thread(() -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "worker of the plugin");
        thread.setContextClassLoader(reference.get());
        var hostile = new Thread(thread::run, "hostile") {
            @Override
            public ClassLoader getContextClassLoader() {
                throw new IllegalStateException("no");
            }
        };
        thread.start();
        hostile.start();
        try {
            var found = VelocityLeakProbe.cheapOnly(world.env.cleaners()).cheap(ticket).toString();
            assertTrue(found.contains("thread worker of the plugin"), found);
            assertTrue(found.contains("not checked: threads (java.lang.IllegalStateException)"), found);
        } finally {
            thread.interrupt();
            hostile.interrupt();
        }
    }

    @Test
    void theDebugSwitchPrintsEveryStepAndCleanerWithItsTime() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        world.down("target");
        world.end();
        assertEquals(List.of(), world.debugLines, "off");
        world.debug = true;
        world.up(EnginePlugins.jar(dir, "target"));
        assertEquals(List.of("PREPARE target", "LOAD/plugin target", "LOAD target", "ENABLE/plugin target", "ENABLE/plugin target", "ENABLE target", "COMMANDS target"), steps());
        world.debugLines.clear();
        world.down("target");
        assertEquals(List.of("DISABLE/wait target", "DISABLE target", "DISABLE/commands target", "DISABLE/listeners target", "DISABLE/wait target",
            "DISABLE/plugin target", "DISABLE/plugin target", "DISABLE/commands target", "DISABLE/listeners target", "DISABLE target",
            "CLEAN/tasks target", "CLEAN/executor target", "CLEAN/wait target", "CLEAN/commands target", "CLEAN/listeners target", "CLEAN/tasks target",
            "CLEAN/permissions target", "CLEAN/wait target", "CLEAN/statics target", "CLEAN/registries target", "CLEAN/event-caches target",
            "CLEAN/jdbc target", "CLEAN/class-loader target", "CLEAN target", "VERIFY_CLEAN target"), steps());
        world.debugLines.clear();
        world.end();
        assertEquals(List.of("FINISH *"), steps());
        var rec = new RecordedScopes();
        world.debug = false;
        assertSame(rec, world.env.debug().around(rec), "nothing is wrapped when it is off");
    }

    /** The lines without the times, which must be numbers. */
    private List<String> steps() {
        return world.debugLines.stream().map(line -> {
            assertTrue(line.matches(".* \\d+[.]\\d"), line);
            return line.substring(0, line.lastIndexOf(' '));
        }).toList();
    }

    @Test
    void theCheapProbeIsCheap() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var probe = VelocityLeakProbe.cheapOnly(world.env.cleaners());
        var live = new kr.hirest.plugman.core.platform.UnloadTicket(TARGET, "1.0", dir, List.of(EngineWorld.loaderOf(world.main("target"))), List.of(), List.of());
        var best = Long.MAX_VALUE;
        for (var i = 0; i < 200; i++) {
            var start = System.nanoTime();
            probe.cheap(live);
            best = Math.min(best, System.nanoTime() - start);
        }
        assertTrue(best <= 2_000_000, best + " ns");
    }

    private List<kr.hirest.plugman.core.platform.Holder> deep(kr.hirest.plugman.core.platform.UnloadTicket ticket) throws Exception {
        var search = kr.hirest.plugman.velocity.probe.DeepSearch.of(world.proxy.server, world.proxy.internals);
        return search.look(ticket, Duration.ofSeconds(20)).get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Unloads the target while the other plugin holds an object of it in a field. */
    private kr.hirest.plugman.core.platform.UnloadTicket downHeld() throws Exception {
        var other = world.main("other");
        other.getClass().getField("held").set(other, world.main("target"));
        return world.down("target");
    }

    @Test
    void theDeepProbeFindsTheFieldOfAnotherPluginAndHoldsNothingItself() throws Exception {
        world.up(EnginePlugins.jar(dir, "other"));
        world.up(EnginePlugins.jar(dir, "target"));
        var ticket = downHeld();
        world.end();
        var found = deep(ticket);
        assertTrue(found.stream().anyMatch(holder -> holder.certain() && holder.where().contains("other") && holder.detail().contains("held")), found.toString());
        var other = world.main("other");
        other.getClass().getField("held").set(other, null);
        var none = deep(ticket);
        assertTrue(none.stream().noneMatch(kr.hirest.plugman.core.platform.Holder::certain), none.toString());
        EngineProbe.reset();
        world.letLatePassesEnd();
        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), ticket.loaders().getFirst()), "the probe left no reference");
    }

    private WeakReference<ClassLoader> cycle(FakePlayers fake) throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var main = world.main("target");
        for (var op : List.of("repeat", "listen", "fireOwn", "shutdownHandler", "loginTask", "loginListener")) EngineWorld.call(main, op);
        EngineWorld.call(main, "command", "mine");
        EngineWorld.call(main, "nobody", "mine2");
        world.container("target").getExecutorService().submit(() -> {
        }).get();
        world.fireChain();
        var ticket = world.down("target");
        assertEquals(List.of(), ticket.residues().stream().filter(line -> !line.startsWith("residue.thread")).toList());
        world.end();
        return ticket.loaders().getFirst();
    }

    @Test
    void theLoadersOfReloadsAreCollected() throws Exception {
        try (var fake = new FakePlayers()) {
            world.proxy.players.add(fake.player(PermissionFunction.ALWAYS_FALSE));
            EngineProbe.at("target.permission", main -> null);
            var before = world.snapshot();
            var first = cycle(fake);
            var second = cycle(fake);
            assertEquals(before, world.snapshot());
            EngineProbe.reset();
            world.letLatePassesEnd();
            assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), first, second));
        }
    }

    @Test
    void aPlayerWhoLoggedInDuringTheReloadGetsTheFunctionOfTheNewInstance() throws Exception {
        try (var fake = new FakePlayers()) {
            EngineProbe.at("target.permission", main -> null);
            var jar = EnginePlugins.jar(dir, "target");
            world.up(jar);
            var old = world.main("target");
            var late = fake.player((PermissionFunction) old.getClass().getMethod("function").invoke(old));
            var prepared = world.engine.prepare(jar, EngineWorld.PLAIN).get();
            world.onEngine(() -> {
                world.engine.unload(TARGET, new RecordedScopes());
                world.engine.load(prepared, EngineWorld.PLAIN, new RecordedScopes());
                return world.proxy.players.add(late);
            });
            var players = world.proxy.internals.players();
            var fresh = world.main("target").getClass().getClassLoader();
            EngineWorld.eventually("the late pass", () -> players.permissionFunction(late).getClass().getClassLoader() == fresh);
        }
    }

    @Test
    void aPlayerWhoLoggedInDuringAnUnloadGetsTheDefaultFunction() throws Exception {
        try (var fake = new FakePlayers()) {
            world.up(EnginePlugins.jar(dir, "target"));
            var old = world.main("target");
            var late = fake.player((PermissionFunction) old.getClass().getMethod("function").invoke(old));
            world.onEngine(() -> {
                world.engine.unload(TARGET, new RecordedScopes());
                return world.proxy.players.add(late);
            });
            var players = world.proxy.internals.players();
            EngineWorld.eventually("the late pass", () -> players.permissionFunction(late).getClass().getClassLoader() != old.getClass().getClassLoader());
        }
    }

    @Test
    void onlyHandlersThatCanSuspendALoginMakeTheLoginPath() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var handles = world.proxy.internals.events();
        var main = world.main("target");
        assertFalse(LoginPath.in(handles, world.proxy.events, world.container("target")));
        EngineWorld.call(main, "loginPlain");
        assertFalse(LoginPath.in(handles, world.proxy.events, world.container("target")));
        EngineWorld.call(main, "loginTask");
        assertTrue(LoginPath.in(handles, world.proxy.events, world.container("target")));
        world.up(EnginePlugins.jar(dir, "second"));
        EngineWorld.call(world.main("second"), "loginListener");
        assertTrue(LoginPath.in(handles, world.proxy.events, world.container("second")));
    }
}
