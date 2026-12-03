package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Permission functions of players and the console, on players and a console of the proxy's own classes. */
class PermissionCleanerTest extends CleanerTest {
    private FakePlayers fake;
    private PermissionCleaner cleaner;

    @BeforeEach
    void players() throws Exception {
        fake = new FakePlayers();
        cleaner = new PermissionCleaner(world.internals, world.server);
    }

    @AfterEach
    void endPlayers() {
        fake.close();
    }

    private PermissionFunction functionOf(com.velocitypowered.api.proxy.Player player) {
        return world.internals.players().permissionFunction(player);
    }

    @Test
    void playersAndTheConsoleGetTheProxysFunctionBackAndOnlyAPlayerIsWrittenOnItsEventLoop() throws Exception {
        var target = world.load("target");
        var other = world.load("other");
        var mine = (PermissionFunction) world.call(target, "permission");
        var theirs = (PermissionFunction) world.call(other, "permission");
        var player = fake.player(mine);
        var bystander = fake.player(theirs);
        var plain = fake.player(PermissionFunction.ALWAYS_FALSE);
        world.players.addAll(List.of(player, bystander, plain));
        world.realConsole = fake.console((PermissionFunction) world.call(target, "permission"));
        assertEquals(2, cleaner.remaining(target.instance().getClass().getClassLoader()));

        var log = ProxyWorld.log();
        assertEquals(2, cleaner.clean(target(target), log));

        assertFalse(target(target).owns(functionOf(player)), "the player has the proxy's function now");
        assertSame(theirs, functionOf(bystander));
        assertSame(PermissionFunction.ALWAYS_FALSE, functionOf(plain));
        assertSame(PermissionFunction.ALWAYS_TRUE, world.internals.players().consolePermissionFunction(world.realConsole));
        assertEquals(1, fake.loopTasks(), "one write, on the event loop of the one player that needed it");
        assertEquals(List.of(new CleanCount("permission-functions", 2)), log.counts());
        assertEquals(0, cleaner.remaining(target(target).loader()));
        assertEquals(0, cleaner.clean(target(target), log), "a second pass changes nothing");
        assertEquals(List.of(), log.residues());
    }

    @Test
    void aBusyEventLoopIsAResidueAndTheWriteStillHappensWhenItGetsFree() throws Exception {
        var target = world.load("target");
        var player = fake.player((PermissionFunction) world.call(target, "permission"));
        world.players.add(player);
        var release = new CountDownLatch(1);
        fake.loop().execute(() -> {
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        var log = ProxyWorld.log();
        assertEquals(0, cleaner.clean(target(target), log));

        assertEquals(List.of("residue.remaining[CLEAN_PERMISSION_FUNCTIONS, 1, event loop]"), log.residues());
        release.countDown();
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (target(target).owns(functionOf(player)) && System.nanoTime() < deadline) Thread.sleep(5);
        assertFalse(target(target).owns(functionOf(player)));
    }
}
