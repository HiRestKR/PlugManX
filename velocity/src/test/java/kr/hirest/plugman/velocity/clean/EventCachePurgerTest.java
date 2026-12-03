package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.RecordingTasks;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The caches that held the classes of a custom event, and the delayed second pass. */
class EventCachePurgerTest extends CleanerTest {
    private Cleaners cleaners;

    @BeforeEach
    void cleaners() {
        cleaners = Cleaners.create(world.internals, world.server);
    }

    /** Another plugin listens to the target's own event class, so the event still has a handler after the target is gone. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerFor(ProxyWorld.Loaded listener, Class<?> eventClass) {
        world.events.register(listener.instance(), (Class) eventClass, (com.velocitypowered.api.event.EventHandler) event -> {
        });
    }

    @Test
    void theCachesOfACustomEventAndOfItsListenerMethodsAreEmptiedAfterTheListenersGo() throws Exception {
        var plugin = world.load("target");
        world.call(plugin, "fireOwn");
        var target = target(plugin);
        var log = ProxyWorld.log();
        assertTrue(cleaners.caches().remaining(target.loader(), target.container()) >= 4, "the event class key and three listener methods");

        cleaners.listeners().clean(target, log);
        var removed = cleaners.caches().purge(target, log);

        assertTrue(removed >= 3, "the proxy drops the event class key itself when listeners go; the method handles stay: removed " + removed);
        assertEquals(0, cleaners.caches().remaining(target.loader(), target.container()));
        assertEquals(new CleanCount("event-caches", removed), log.counts().stream().filter(c -> c.what().equals("event-caches")).findFirst().orElseThrow());
        assertEquals(0, cleaners.caches().purge(target, log), "a second purge finds nothing");
        assertEquals(List.of(), log.residues());
    }

    @Test
    void theEventTypeTrackerForgetsTheTargetsEventTypesAndKeepsTheOthers() throws Exception {
        var plugin = world.load("target");
        world.call(plugin, "fireSub");
        var target = target(plugin);
        var events = world.internals.events();
        var friends = events.friends(events.eventTypeTracker(world.events));
        var base = kr.hirest.plugman.velocity.testkit.BaseEvent.class;
        assertTrue(((java.util.Set<?>) friends.get(base)).stream().anyMatch(target::owns), "the set of the application's base type holds the target's event type: " + friends.get(base));

        cleaners.listeners().clean(target, ProxyWorld.log());
        cleaners.caches().purge(target, ProxyWorld.log());

        var kept = friends.get(base);
        assertTrue(kept == null || ((java.util.Set<?>) kept).stream().noneMatch(target::owns), "the set is rebuilt without the target's types");
        assertEquals(0, cleaners.caches().remaining(target.loader(), target.container()));
    }

    @Test
    void aKeyThatAnEventInFlightBringsBackIsRemovedByTheDelayedPass() throws Exception {
        var plugin = world.load("target");
        var other = world.load("other");
        var ownEvent = plugin.instance().getClass().getClassLoader().loadClass("tp.Main$OwnEvent");
        registerFor(other, ownEvent);
        world.call(plugin, "fireOwn");
        var target = target(plugin);
        cleaners.listeners().clean(target, ProxyWorld.log());
        cleaners.caches().purge(target, ProxyWorld.log());
        assertEquals(0, cleaners.caches().remaining(target.loader(), target.container()));

        world.call(plugin, "fireOwn");
        assertTrue(cleaners.caches().remaining(target.loader(), target.container()) >= 1, "the event brought its class back into the cache");
        var tasks = new RecordingTasks();
        var late = new ArrayList<CleanLog>();
        var steps = new AtomicInteger();
        cleaners.caches().purgeLater(tasks, Duration.ofSeconds(5), target, ProxyWorld.log(), ProxyWorld::log, List.of((loader, log) -> steps.incrementAndGet()), late::add);
        assertEquals(List.of(Duration.ofSeconds(5)), tasks.delays());
        assertTrue(cleaners.caches().remaining(target.loader(), target.container()) >= 1, "nothing happens before the delay is over");

        tasks.runAll();

        assertEquals(0, cleaners.caches().remaining(target.loader(), target.container()));
        assertEquals(1, late.size());
        assertEquals(1, steps.get());
        assertTrue(late.getFirst().counts().stream().anyMatch(c -> c.what().equals("event-caches")), late.getFirst().counts().toString());
    }
}
