package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The registries of the real {@code VelocityPluginManager}. */
class RegistryCleanerTest extends CleanerTest {
    private RegistryCleaner cleaner;

    @BeforeEach
    void cleaner() {
        cleaner = new RegistryCleaner(world.internals, world.plugins);
    }

    @Test
    void theGateRemovesOnlyTheInstanceEntry() throws Exception {
        var target = world.load("target");
        var log = ProxyWorld.log();

        assertTrue(cleaner.closeGate(target(target), log));

        assertTrue(world.plugins.fromInstance(target.instance()).isEmpty());
        assertTrue(world.plugins.getPlugin("target").isPresent());
        assertTrue(world.plugins.getPlugins().contains(target.container()));
        assertFalse(cleaner.closeGate(target(target), log), "closing twice changes nothing");
        assertEquals(List.of(), log.counts());
    }

    @Test
    void theWholeRemovalTakesEveryIdAndTheSetAndLeavesOthers() throws Exception {
        var target = world.load("target", "target-alias");
        var other = world.load("other");
        assertTrue(world.plugins.getPlugin("target-alias").isPresent());
        assertEquals(3, cleaner.remaining(target(target)));

        var log = ProxyWorld.log();
        assertTrue(cleaner.clean(target(target), log));

        assertTrue(world.plugins.getPlugin("target").isEmpty());
        assertTrue(world.plugins.getPlugin("target-alias").isEmpty());
        assertTrue(world.plugins.fromInstance(target.instance()).isEmpty());
        assertFalse(world.plugins.getPlugins().contains(target.container()), "the plugins set is purged, which 3.2.1 did not do");
        assertTrue(world.plugins.getPlugin("other").isPresent());
        assertTrue(world.plugins.getPlugins().contains(other.container()));
        assertEquals(0, cleaner.remaining(target(target)));
        assertEquals(List.of(new CleanCount("plugin-list", 1)), log.counts());
    }

    @Test
    void aSecondRemovalChangesNothing() throws Exception {
        var target = world.load("target");
        var log = ProxyWorld.log();
        assertTrue(cleaner.clean(target(target), log));
        assertFalse(cleaner.clean(target(target), log));
        assertEquals(List.of(new CleanCount("plugin-list", 1)), log.counts());
        assertEquals(List.of(), log.residues());
    }

    @Test
    void registeringAndUnregisteringOtherPluginsWhileTheTargetGoesNeverBreaksAnIteration() throws Exception {
        var plugins = world.internals.plugins();
        var stop = new AtomicBoolean();
        var failures = new AtomicInteger();
        var writer = Thread.ofPlatform().daemon().start(() -> {
            var n = 0L;
            while (!stop.get()) {
                var container = new Fakes.Container("bystander" + (n++ % 4), new Object());
                plugins.pluginsById(world.plugins).put(container.getDescription().getId(), container);
                plugins.plugins(world.plugins).add(container);
                plugins.pluginsById(world.plugins).remove(container.getDescription().getId());
                plugins.plugins(world.plugins).remove(container);
            }
        });
        try {
            for (var round = 0; round < 200; round++) {
                var target = world.load("target");
                try {
                    var log = ProxyWorld.log();
                    cleaner.closeGate(target(target), log);
                    assertTrue(cleaner.clean(target(target), log));
                    assertEquals(0, cleaner.remaining(target(target)));
                    assertEquals(List.of(), log.residues());
                } catch (ConcurrentModificationException e) {
                    failures.incrementAndGet();
                }
            }
        } finally {
            stop.set(true);
            writer.join(60_000);
        }
        assertEquals(0, failures.get());
    }
}
