package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import kr.hirest.plugman.velocity.testkit.RecordingTasks;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A thread of the dead plugin can still use its container: the delayed pass must clean what it registers. */
class LatePassTest extends CleanerTest {
    @Test
    void whatTheDeadPluginRegistersThroughItsContainerIsCleanedByTheDelayedPass() throws Exception {
        var plugin = world.load("target");
        var c = Cleaners.create(world.internals, world.server);
        var target = target(plugin);
        var log = ProxyWorld.log();
        c.listeners().clean(target, log);
        c.registries().closeGate(target, log);
        c.registries().clean(target, log);

        world.call(plugin, "listenVia", plugin.container());
        world.call(plugin, "laterVia", plugin.container());
        assertTrue(c.listeners().remaining(target) > 0, "the container still works as a plugin argument");
        assertTrue(c.tasks().remaining(target) > 0);

        var tasks = new RecordingTasks();
        var late = new ArrayList<CleanLog>();
        c.caches().purgeLater(tasks, Duration.ofSeconds(5), target, log, ProxyWorld::log, List.of(), late::add);
        tasks.runAll();

        assertEquals(0, c.listeners().remaining(target));
        assertEquals(0, c.tasks().remaining(target));
        assertEquals(1, late.size());
    }
}
