package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One unload: its order, what it leaves after every kind of failure, and what other plugins notice (nothing). */
class VelocityUnloaderTest extends EngineTest {
    private EngineException refused(String id, RecordedScopes scopes) {
        return assertThrows(EngineException.class, () -> world.onEngine(() -> world.engine.unload(new PluginId(id), scopes)));
    }

    @Test
    void theOrderOfAnUnload() throws Exception {
        world.up(EnginePlugins.jar(dir, "other"));
        var before = world.snapshot();
        world.up(EnginePlugins.jar(dir, "target"));
        var main = world.main("target");
        var container = world.container("target");
        EngineWorld.call(main, "command", "mine");
        EngineWorld.call(main, "repeat");
        for (var point : List.of("target.preShutdown", "target.shutdown")) {
            EngineProbe.at(point, instance -> {
                assertSame(null, world.proxy.commands.getCommandMeta("mine"), "commands are off first");
                assertFalse(world.fireChain().contains("target"), "then the listeners");
                assertSame(container, world.proxy.plugins.fromInstance(main).orElseThrow(), "the gate is still open");
                assertFalse(container.getExecutorService().isShutdown(), "the executor still works");
                assertFalse(world.proxy.internals.schedulers().tasksByPlugin(world.proxy.scheduler).isEmpty(), "the tasks still run");
                EngineWorld.call(main, "command", "late");
                EngineWorld.call(main, "listen");
                EngineWorld.call(main, "repeat");
                return null;
            });
        }
        var pool = container.getExecutorService();
        var scopes = new RecordedScopes();
        var ticket = world.down("target", scopes);

        assertEquals(List.of(), ticket.residues().stream().filter(line -> !line.startsWith("residue.thread")).toList());
        assertEquals(before, world.snapshot());
        assertEquals(List.of("target.preShutdown", "target.shutdown"), EngineProbe.trace().stream().filter(line -> line.endsWith("hutdown")).toList(),
            "each once, to the target only");
        assertEquals(List.of("DISABLE target", "DISABLE target", "code DISABLE target", "code DISABLE target", "CLEAN target", "VERIFY_CLEAN target"), scopes.withoutWaits());
        assertEquals(List.of("wait DISABLE target", "wait DISABLE target", "wait CLEAN target", "wait CLEAN target"),
            scopes.lines.stream().filter(line -> line.startsWith("wait ")).toList(), "links, drain, tasks and executor, tasks and event loops");
        assertTrue(scopes.cleaned.isEmpty(), "K6: counts are in the ticket");
        assertTrue(ticket.cleaned().toString().contains("tasks"), ticket.cleaned().toString());
        assertTrue(pool.isShutdown());
        assertSame(world.env.cleaners().executors().proxyPool().getClass(), container.getExecutorService().getClass(), "the wrapper that cannot be shut down");
        assertEquals("1.0", ticket.version());
        assertEquals(1, ticket.loaders().size());
        assertTrue(world.fireChain().contains("other"));
    }

    @Test
    void workThatIsLeftOnTheExecutorCannotRegisterAnyMore() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var main = world.main("target");
        var pool = world.container("target").getExecutorService();
        var registered = new CompletableFuture<Boolean>();
        pool.execute(() -> {
            while (!pool.isShutdown()) Thread.onSpinWait();
            registered.complete(world.proxy.plugins.fromInstance(main).isPresent());
        });
        world.down("target");
        assertFalse(registered.get(60, TimeUnit.SECONDS), "the gate is closed before the executor is retired");
    }

    @Test
    void whatIsNotAPluginIsRefusedAndNothingChanges() throws Exception {
        world.up(EnginePlugins.jar(dir, "a.jar", "target", EnginePlugins.MAIN, ",\"provides\":[\"alias\"]"));
        var before = world.snapshot();
        for (var id : List.of("velocity", "alias", "nobody")) {
            var thrown = refused(id, new RecordedScopes());
            assertEquals(Left.INTACT, thrown.left(), id);
            assertEquals(Step.PLAN, thrown.step(), id);
            assertTrue(thrown.ticket().isEmpty(), id);
        }
        assertEquals(before, world.snapshot());
        world.down("target");
        assertEquals(Left.INTACT, refused("target", new RecordedScopes()).left());
    }

    @Test
    void aFailureBeforeTheFirstRemovalLeavesThePluginIntact() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var before = world.snapshot();
        var thrown = refused("target", new RecordedScopes() {
            @Override
            public Scope enter(Step s, PluginId id) {
                throw new IllegalStateException("no clock");
            }
        });
        assertEquals(Left.INTACT, thrown.left());
        assertEquals(before, world.snapshot());
        assertEquals(List.of("target"), world.fireChain());
    }

    @Test
    void aPluginThatStaysRegisteredIsAFailureThatNamesIt() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var plugins = world.proxy.internals.plugins();
        var real = plugins.plugins(world.proxy.plugins);
        plugins.setPlugins(world.proxy.plugins, new CopyOnWriteArraySet<>(real) {
            @Override
            public boolean removeIf(Predicate<? super com.velocitypowered.api.plugin.PluginContainer> filter) {
                return false;
            }
        });
        var thrown = refused("target", new RecordedScopes());
        assertEquals(Step.VERIFY_CLEAN, thrown.step());
        assertEquals(Left.DISABLED_LISTED, thrown.left());
        assertEquals("failure.still-listed[target]", thrown.getMessage());
        assertEquals(1, thrown.ticket().orElseThrow().loaders().size());
        assertEquals(List.of(), thrown.ticket().orElseThrow().residues(), "core adds both up");
        assertFalse(thrown.residues().isEmpty());
        real.removeIf(container -> container.getDescription().getId().equals("target"));
        plugins.setPlugins(world.proxy.plugins, real);
    }

    @Test
    void aDefectInTheMiddleSaysWhatIsLeft() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var thrown = refused("target", new RecordedScopes() {
            @Override
            public Scope enter(Step s, PluginId id) {
                if (s == Step.VERIFY_CLEAN) throw new IllegalStateException("no clock");
                return super.enter(s, id);
            }
        });
        assertEquals(Left.REMOVED, thrown.left(), "everything was taken out before");
        assertTrue(thrown.getMessage().contains("no clock"));
        assertTrue(thrown.ticket().isPresent());
        assertFalse(world.proxy.plugins.isLoaded("target"));
    }

    @Test
    void aShutdownHandlerThatThrowsIsAResidue() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        EngineProbe.at("target.preShutdown", main -> {
            throw new IllegalStateException("first");
        });
        EngineProbe.at("target.shutdown", main -> {
            throw new NoClassDefFoundError("second");
        });
        var residues = world.down("target").residues().toString();
        assertTrue(residues.contains("residue.plugin-error[ProxyPreShutdownEvent, java.lang.IllegalStateException: first]"), residues);
        assertTrue(residues.contains("second"), residues);
        assertFalse(world.proxy.plugins.isLoaded("target"));
    }

    @Test
    void aShutdownHandlerThatHangsIsAResidueAndKeepsThePluginFromBeingQuiet() throws Exception {
        var go = new CountDownLatch(1);
        world.up(EnginePlugins.jar(dir, "target"));
        EngineProbe.at("target.shutdown", main -> {
            go.await();
            return null;
        });
        var ticket = world.down("target");
        assertTrue(ticket.residues().toString().contains("residue.lifecycle-timeout[ProxyShutdownEvent"), ticket.residues().toString());
        assertFalse(world.proxy.plugins.isLoaded("target"));
        assertFalse(world.onEngine(() -> world.engine.quiet(new PluginId("target"))));
        go.countDown();
        EngineWorld.eventually("quiet", () -> world.onEngine(() -> world.engine.quiet(new PluginId("target"))));
    }

    @Test
    void anExecutorThatThePluginStopsInItsShutdownHandlerIsNoProblem() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        EngineProbe.at("target.preShutdown", main -> {
            ((ExecutorService) EngineWorld.field(main, "pool")).shutdownNow();
            return null;
        });
        assertEquals(List.of(), world.down("target").residues());
        assertTrue(EngineProbe.trace().contains("target.shutdown"));
    }

    @Test
    void aPluginThatUsesTheClassesOfTheTargetIsOnlyReported() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        world.linkage = (target, jar, all) -> CompletableFuture.completedFuture(
            new LinkReport(Map.of(new PluginId("user"), new Link("a.B", true)), List.of()));
        assertEquals(List.of("residue.still-linked[user]"), world.down("target").residues());
        world.up(EnginePlugins.jar(dir, "target"));
        world.linkage = (target, jar, all) -> CompletableFuture.failedFuture(new IllegalStateException("no scan"));
        assertTrue(world.down("target").residues().toString().contains("no scan"));
        assertFalse(world.proxy.plugins.isLoaded("target"));
    }

    @Test
    void aPluginThatIsStillInitialisingIsToldToStopAndNeverGoesLive() throws Exception {
        var go = new CountDownLatch(1);
        EngineProbe.at("target.init", main -> {
            go.await();
            return null;
        });
        world.up(EnginePlugins.jar(dir, "target"));
        world.end();
        world.down("target");
        assertTrue(EngineProbe.trace().contains("target.shutdown"));
        go.countDown();
        EngineWorld.eventually("the init is over", () -> world.onEngine(() -> world.engine.quiet(new PluginId("target"))));
        world.onEngine(() -> null);
        assertFalse(world.fireChain().contains("target"));
        assertFalse(EngineProbe.trace().contains("target.bound"));
    }

    @Test
    void eventsThatRunDuringAnUnloadAllEndAndOthersHearThemAll() throws Exception {
        world.up(EnginePlugins.jar(dir, "other"));
        world.up(EnginePlugins.jar(dir, "target"));
        EngineWorld.call(world.main("target"), "listen");
        var stop = new AtomicBoolean();
        var problems = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var threads = new ArrayList<Thread>();
        for (var i = 0; i < 4; i++) {
            threads.add(Thread.ofPlatform().start(() -> {
                while (!stop.get()) {
                    try {
                        var trace = world.proxy.events.fire(new ChainEvent()).get(60, TimeUnit.SECONDS).trace;
                        if (trace.stream().filter("other"::equals).count() != 1) problems.add(trace.toString());
                    } catch (Exception e) {
                        problems.add(e.toString());
                    }
                }
            }));
        }
        var prepared = world.engine.prepare(EnginePlugins.jar(dir, "again.jar", "target", EnginePlugins.MAIN, ""), EngineWorld.PLAIN).get();
        var ticket = world.down("target");
        assertFalse(world.fireChain().contains("target"));
        world.onEngine(() -> world.engine.load(prepared, EngineWorld.PLAIN, new RecordedScopes()));
        assertTrue(world.fireChain().contains("target"));
        world.down("target");
        stop.set(true);
        for (var thread : threads) thread.join(10_000);
        assertEquals(List.of(), problems);
        assertEquals(List.of(), ticket.residues().stream().filter(line -> !line.contains("residue.thread")).toList());
    }
}
