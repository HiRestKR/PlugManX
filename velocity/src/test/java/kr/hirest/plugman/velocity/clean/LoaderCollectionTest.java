package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.permission.PermissionFunction;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import kr.hirest.plugman.velocity.testkit.Collect;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import kr.hirest.plugman.velocity.testkit.RecordingTasks;
import net.kyori.adventure.text.event.ClickCallback;
import org.junit.jupiter.api.Test;

import java.io.Closeable;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The goal of the whole package: after every cleaner has run in the documented order and the loader is closed, the plugin's
 * class loader is collected. The plugin uses everything that holds a loader (listeners with a custom event, commands, tasks,
 * the executor, a JDBC driver, a click callback, a translator, a handler adapter, a permission function of a player); no
 * explicit collection is requested, only allocation pressure.
 */
class LoaderCollectionTest extends CleanerTest {
    private static void registerClick(Object callback) throws Exception {
        var type = ProxyJar.type("adventure.ClickCallbackManager");
        type.getMethod("register", ClickCallback.class, ClickCallback.Options.class)
            .invoke(type.getField("INSTANCE").get(null), callback, ClickCallback.Options.builder().build());
    }

    /** Loads, uses and unloads a plugin; everything that refers to it is a local of this method. */
    private static WeakReference<ClassLoader> loadUseAndUnload(ProxyWorld world, FakePlayers fake, RecordingTasks tasks, List<CleanLog> late)
        throws Exception {
        var plugin = world.load("target");
        var c = Cleaners.create(world.internals, world.server);
        world.call(plugin, "listen");
        world.call(plugin, "simple", true, "tcmd", "tcmd2");
        world.call(plugin, "brigadier", false, "tbrig");
        world.call(plugin, "repeat");
        world.call(plugin, "later");
        world.call(plugin, "fireOwn");
        world.call(plugin, "fireSub");
        world.call(plugin, "driver");
        world.call(plugin, "translator");
        world.call(plugin, "adapter");
        registerClick(world.call(plugin, "click"));
        plugin.container().getExecutorService().submit(() -> {
        }).get();
        var player = fake.player((PermissionFunction) world.call(plugin, "permission"));
        world.players.add(player);
        world.events.fire(new ChainEvent()).get();

        var target = CleanTarget.of(plugin.container());
        var reference = target.weakLoader();
        var log = ProxyWorld.log();
        c.commands().clean(target, log);
        c.listeners().clean(target, log);
        c.drain().await(target, Set.of(), false, log);
        c.registries().closeGate(target, log);
        c.commands().clean(target, log);
        c.listeners().clean(target, log);
        c.tasks().clean(target, log);
        c.executors().retire(target, log);
        c.commands().clean(target, log);
        c.listeners().clean(target, log);
        c.tasks().clean(target, log);
        c.permissions().clean(target, log);
        c.statics().clean(target, log);
        c.registries().clean(target, log);
        c.caches().purge(target, log);
        c.caches().purgeLater(tasks, Duration.ofSeconds(5), target, log, ProxyWorld::log, List.of(), late::add);
        c.jdbc().deregister(target, log);
        ((Closeable) target.loader()).close();
        var verified = new CleanVerifier(c).verify(target, false, log);

        assertEquals(0, verified.found(), "nothing is left for the verifier: " + log.counts());
        assertEquals(0, verified.left());
        assertEquals(List.of(), log.residues());
        world.players.remove(player);
        return reference;
    }

    @Test
    void theLoaderOfAPluginThatUsedEverythingIsCollectedAndTheLatePassNeverHoldsIt() throws Exception {
        var tasks = new RecordingTasks();
        var late = new ArrayList<CleanLog>();
        WeakReference<ClassLoader> reference;
        try (var fake = new FakePlayers()) {
            reference = loadUseAndUnload(world, fake, tasks, late);
        }

        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), reference), "the class loader of the unloaded plugin is still held");
        assertEquals(1, tasks.pending(), "the delayed pass is still waiting, and it did not keep the loader");

        tasks.runAll();
        assertEquals(List.of(), late, "the loader is gone, so the late pass has nothing to do");
    }
}
