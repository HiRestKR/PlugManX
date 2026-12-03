package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.Player;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The permissions of the players who are there when a permission plugin is loaded, and of those in the middle of a login. */
class PermissionsTest extends EngineTest {
    private FakePlayers fake;

    @BeforeEach
    void players() throws Exception {
        fake = new FakePlayers();
        EngineProbe.at("target.permission", main -> null);
    }

    @AfterEach
    void noPlayers() {
        fake.close();
    }

    private PermissionFunction functionOf(Player player) {
        return world.proxy.internals.players().permissionFunction(player);
    }

    private ClassLoader loader(String id) {
        return world.main(id).getClass().getClassLoader();
    }

    private boolean from(String id, Player player) {
        return functionOf(player).getClass().getClassLoader() == loader(id);
    }

    private long asked() {
        return EngineProbe.trace().stream().filter("target.permission"::equals).count();
    }

    private void afterBothPasses() throws Exception {
        Thread.sleep(700);
        world.onEngine(() -> null);
    }

    @Test
    void aPlayerWhoseLoginOverlappedTheLoadIsAskedForLater() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        var late = fake.player(PermissionFunction.ALWAYS_UNDEFINED);
        world.proxy.players.add(late);
        EngineWorld.eventually("the plugin is asked", () -> from("target", late));
    }

    @Test
    void aPlayerWhoseLoginOverlappedAReloadIsAskedForLater() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        world.up(jar);
        world.down("target");
        var late = fake.player(PermissionFunction.ALWAYS_UNDEFINED);
        world.up(jar);
        Thread.sleep(150);
        world.proxy.players.add(late);
        EngineWorld.eventually("the second question comes too", () -> from("target", late));
    }

    @Test
    void aPlayerWhoStillHasTheDefaultFunctionIsAskedForAgain() throws Exception {
        EngineProbe.reset();
        var player = fake.player(PermissionFunction.ALWAYS_UNDEFINED);
        world.proxy.players.add(player);
        world.up(EnginePlugins.jar(dir, "target"));
        assertSame(PermissionFunction.ALWAYS_UNDEFINED, functionOf(player));
        EngineProbe.at("target.permission", main -> null);
        EngineWorld.eventually("asked again", () -> from("target", player));
    }

    @Test
    void whoHasAFunctionIsNotAskedForAgain() throws Exception {
        var mine = fake.player(PermissionFunction.ALWAYS_UNDEFINED);
        world.proxy.players.add(mine);
        world.up(EnginePlugins.jar(dir, "target"));
        EngineWorld.eventually("asked", () -> from("target", mine));
        var joined = fake.player((PermissionFunction) world.main("target").getClass().getMethod("function").invoke(world.main("target")));
        world.proxy.players.add(joined);
        var before = asked();
        afterBothPasses();
        assertEquals(before, asked(), "both have a function of the plugin");
    }

    @Test
    void aPlayerWithTheFunctionOfAnotherPluginIsAskedForOnce() throws Exception {
        EngineProbe.reset();
        var player = fake.player(PermissionFunction.ALWAYS_TRUE);
        world.proxy.players.add(player);
        world.up(EnginePlugins.jar(dir, "target"));
        EngineProbe.at("target.permission", main -> null);
        afterBothPasses();
        assertSame(PermissionFunction.ALWAYS_TRUE, functionOf(player));
        assertEquals(0, asked());
    }

    @Test
    void aPluginThatIsGoneIsNotAsked() throws Exception {
        world.up(EnginePlugins.jar(dir, "target"));
        world.down("target");
        var before = asked();
        var late = fake.player(PermissionFunction.ALWAYS_UNDEFINED);
        world.proxy.players.add(late);
        afterBothPasses();
        assertEquals(before, asked());
        assertSame(PermissionFunction.ALWAYS_UNDEFINED, functionOf(late));
    }

    @Test
    void aPluginThatWrapsTheProviderWrapsWhatThePlayerHas() throws Exception {
        EngineProbe.at("target.wrap", main -> null);
        var player = fake.player(PermissionFunction.ALWAYS_TRUE);
        world.proxy.players.add(player);
        var console = fake.console(PermissionFunction.ALWAYS_FALSE);
        world.proxy.realConsole = console;
        world.up(EnginePlugins.jar(dir, "target"));
        EngineWorld.eventually("wrapped", () -> from("target", player));
        assertEquals(Tristate.TRUE, functionOf(player).getPermissionValue("other.plugin"));
        assertEquals(Tristate.FALSE, world.proxy.internals.players().consolePermissionFunction(console).getPermissionValue("other.plugin"));
    }

    @Test
    void functionsAreMadeOnTheExecutorOfThePlugin() throws Exception {
        for (var i = 0; i < 40; i++) world.proxy.players.add(fake.player(PermissionFunction.ALWAYS_UNDEFINED));
        var threads = new CopyOnWriteArrayList<String>();
        EngineProbe.at("target.create", main -> threads.add(Thread.currentThread().getName()));
        world.up(EnginePlugins.jar(dir, "target"));
        assertEquals(41, threads.size());
        assertEquals(List.of(), threads.stream().filter(name -> !name.startsWith("target - Task Executor")).toList());
    }

    @Test
    void aProviderThatNeverReturnsDoesNotHoldTheEngineThread() throws Exception {
        var go = new java.util.concurrent.CountDownLatch(1);
        world.proxy.players.add(fake.player(PermissionFunction.ALWAYS_UNDEFINED));
        EngineProbe.at("target.create", main -> {
            go.await(120, java.util.concurrent.TimeUnit.SECONDS);
            return null;
        });
        var start = System.nanoTime();
        world.up(EnginePlugins.jar(dir, "target"));
        assertTrue(System.nanoTime() - start < 60_000_000_000L, "the proxy waited for a step that is blocked");
        go.countDown();
        assertTrue(world.notes.toString().contains("PermissionsSetupEvent"), world.notes.toString());
    }

    @Test
    void manyPlayersAreAskedForInSmallGroups() throws Exception {
        for (var i = 0; i < 80; i++) world.proxy.players.add(fake.player(PermissionFunction.ALWAYS_UNDEFINED));
        var inside = new AtomicInteger();
        var most = new AtomicInteger();
        EngineProbe.at("target.permission", main -> {
            most.accumulateAndGet(inside.incrementAndGet(), Math::max);
            Thread.sleep(15);
            return inside.decrementAndGet();
        });
        world.up(EnginePlugins.jar(dir, "target"));
        assertTrue(most.get() <= 17, "16 players and the console, not " + most.get());
        EngineWorld.eventually("everybody", () -> world.proxy.players.stream().allMatch(player -> from("target", player)));
        assertFalse(world.notes.toString().contains("PermissionsSetupEvent"), world.notes.toString());
    }
}
