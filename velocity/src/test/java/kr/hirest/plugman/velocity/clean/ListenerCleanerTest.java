package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.event.Continuation;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Listeners and in-flight handler arrays on the real {@code VelocityEventManager}. */
class ListenerCleanerTest extends CleanerTest {
    private ListenerCleaner cleaner;
    private RegistryCleaner registry;
    private ExecutorRetirer executors;

    @BeforeEach
    void cleaners() {
        cleaner = new ListenerCleaner(world.internals, world.events, world.plugins);
        registry = new RegistryCleaner(world.internals, world.plugins);
        executors = new ExecutorRetirer(world.internals, world.plugins);
    }

    private Continuation suspended(ProxyWorld.Loaded holder) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (world.field(holder, "held") == null && System.nanoTime() < deadline) Thread.sleep(5);
        return (Continuation) world.field(holder, "held");
    }

    @Test
    void anEventSuspendedByAnotherPluginPassesTheTargetAndCompletes() throws Exception {
        var holder = world.load("holder");
        var target = world.load("target");
        world.call(holder, "listen");
        world.call(holder, "hold");
        world.call(target, "listen");
        var event = new ChainEvent();
        CompletableFuture<ChainEvent> future = world.events.fire(event);
        assertNotNull(suspended(holder), "the holder suspended the event, the target is next in the chain");
        assertFalse(future.isDone());

        var log = ProxyWorld.log();
        var result = cleaner.clean(target(target), log);
        registry.closeGate(target(target), log);
        executors.retire(target(target), log);
        assertTrue(result.unregistered() >= 2, result.toString());
        assertTrue(result.neutralised() >= 1, result.toString());

        ((Continuation) world.field(holder, "held")).resume();
        future.get(60, TimeUnit.SECONDS);

        assertEquals(0, world.number(target, "chainRuns"), "the target's handler must not run after it is unloaded");
        assertEquals(List.of("holder"), event.trace);
        assertTrue(log.counts().contains(new CleanCount("in-flight-handlers", result.neutralised())), log.counts().toString());
        assertEquals(List.of(), log.residues());
    }

    @Test
    void theProxyDropsTheCachedArraysSoTheSnapshotMustComeBeforeUnregistering() throws Exception {
        var holder = world.load("holder");
        var target = world.load("target");
        world.call(holder, "listen");
        world.call(holder, "hold");
        world.call(target, "listen");
        CompletableFuture<ChainEvent> future = world.events.fire(new ChainEvent());
        assertNotNull(suspended(holder));
        assertEquals(1, cleaner.remaining(target(target)) - registeredOnly(target), "one cached array holds the target");

        cleaner.clean(target(target), ProxyWorld.log());

        assertEquals(0, cleaner.remaining(target(target)));
        ((Continuation) world.field(holder, "held")).resume();
        future.get(60, TimeUnit.SECONDS);
        assertEquals(0, world.number(target, "chainRuns"));
    }

    private int registeredOnly(ProxyWorld.Loaded plugin) {
        var count = 0;
        for (var registration : world.internals.events().handlersByType(world.events).values()) {
            if (world.internals.events().plugin(registration) == plugin.container()) count++;
        }
        return count;
    }

    @Test
    void aPassAfterTheInstanceLeftThePluginRegistryStillWorks() throws Exception {
        var target = world.load("target");
        world.call(target, "listen");
        var log = ProxyWorld.log();
        assertTrue(registry.closeGate(target(target), log));
        assertTrue(world.plugins.fromInstance(target.instance()).isEmpty());

        var result = cleaner.clean(target(target), log);

        assertTrue(result.unregistered() >= 2);
        assertEquals(0, cleaner.remaining(target(target)));
        assertEquals(List.of(), log.residues());
    }

    @Test
    void everyPassTakesAFreshSnapshot() throws Exception {
        var holder = world.load("holder");
        var target = world.load("target");
        world.call(holder, "listen");
        world.call(holder, "hold");
        world.call(target, "listen");
        world.events.fire(new ChainEvent());
        assertNotNull(suspended(holder));
        cleaner.clean(target(target), ProxyWorld.log());

        world.call(target, "listen");
        world.set(holder, "held", null);
        CompletableFuture<ChainEvent> second = world.events.fire(new ChainEvent());
        assertNotNull(suspended(holder));
        var again = cleaner.clean(target(target), ProxyWorld.log());

        assertTrue(again.neutralised() >= 1, "the array of the second event was not in the first snapshot: " + again);
        ((Continuation) world.field(holder, "held")).resume();
        second.get(60, TimeUnit.SECONDS);
        assertEquals(0, world.number(target, "chainRuns"));
    }

    @Test
    void aSecondCleanChangesNothing() throws Exception {
        var target = world.load("target");
        world.call(target, "listen");
        var log = ProxyWorld.log();
        cleaner.clean(target(target), log);
        var counts = log.counts();

        var again = cleaner.clean(target(target), log);

        assertEquals(new ListenerCleaner.Result(0, 0), again);
        assertEquals(counts, log.counts());
        assertEquals(List.of(), log.residues());
    }
}
