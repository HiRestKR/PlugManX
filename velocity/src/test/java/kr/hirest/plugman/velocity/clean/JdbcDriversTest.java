package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.InitLog;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** JDBC drivers of the target, deregistered from a helper class that lives in the target's own class loader. */
class JdbcDriversTest extends CleanerTest {
    private JdbcDrivers drivers;

    @BeforeEach
    void drivers() {
        drivers = new JdbcDrivers(world.internals);
    }

    @Test
    void theSweepNeverInitialisesADriverClassTheTargetHasNotLoaded() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        InitLog.clear();
        world.call(other, "driver");
        assertEquals(1, InitLog.entries().size());
        try {
            var log = ProxyWorld.log();

            assertEquals(0, drivers.deregister(target(target), log));

            assertEquals(1, InitLog.entries().size(), "the target's copy of the driver class was never initialised: " + InitLog.entries());
            assertEquals(1, world.call(other, "drivers"), "the other plugin's driver stays");
            assertEquals(List.of(), log.residues());
        } finally {
            drivers.deregister(target(other), ProxyWorld.log());
        }
    }

    @Test
    void aDriverClassWhoseInitialisationFailsDoesNotEndTheSweep() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        world.call(other, "faulty");
        world.call(target, "loadFaulty");
        world.call(target, "driver");
        System.setProperty("tp.faulty", "true");
        try {
            var log = ProxyWorld.log();

            var count = drivers.deregister(target(target), log);

            assertEquals(1, count, "the target's driver goes although another one raised an error: " + log.residues());
            assertEquals(List.of(), log.residues());
        } finally {
            System.clearProperty("tp.faulty");
            drivers.deregister(target(other), ProxyWorld.log());
        }
    }

    @Test
    void theTargetsDriverIsDeregisteredAndAnotherPluginsStays() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        world.call(target, "driver");
        world.call(other, "driver");
        assertEquals(1, world.call(target, "drivers"));
        try {
            var log = ProxyWorld.log();

            assertEquals(1, drivers.deregister(target(target), log));

            assertEquals(0, world.call(target, "drivers"));
            assertEquals(1, world.call(other, "drivers"), "the other plugin's driver stays");
            assertEquals(0, drivers.deregister(target(target), log), "a second call finds the helper class again and nothing to do");
            assertEquals(List.of(new CleanCount("jdbc-drivers", 1)), log.counts());
            assertEquals(List.of(), log.residues());
        } finally {
            drivers.deregister(target(other), ProxyWorld.log());
        }
    }
}
