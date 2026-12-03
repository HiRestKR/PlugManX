package kr.hirest.plugman.velocity.clean;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;

/** The recount: what the cleaners did not do is found, removed, counted, and a second recount finds nothing. */
class CleanVerifierTest extends CleanerTest {
    @Test
    void aPluginWithTheSameDisplayNameDoesNotMakeTheVerifierWaitOrReportAnExecutor() throws Exception {
        var target = world.loadNamed("target", "Same");
        var twin = world.loadNamed("twin", "Same");
        twin.container().getExecutorService().submit(() -> {
        }).get();
        var log = ProxyWorld.log();

        var verified = new CleanVerifier(Cleaners.create(world.internals, world.server)).verify(target(target), false, log);

        assertEquals(0, verified.left(), log.residues().toString());
        assertEquals(List.of(), log.residues());
    }

    @Test
    void aPoolThatIsStillRunningIsReportedByTheVerifierOnceWhateverTheCollectorDid() throws Exception {
        var plugin = world.load("target");
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        plugin.container().getExecutorService().execute(() -> {
            started.countDown();
            try {
                release.await(60, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(started.await(60, java.util.concurrent.TimeUnit.SECONDS));
        var base = Cleaners.create(world.internals, world.server);
        var retirer = new ExecutorRetirer(world.internals, world.plugins, java.time.Duration.ofMillis(100));
        var cleaners = new Cleaners(base.internals(), base.commands(), base.listeners(), base.caches(), base.tasks(), retirer, base.registries(),
            base.permissions(), base.packets(), base.statics(), base.jdbc(), base.drain(), base.initializers());
        var log = ProxyWorld.log();
        assertFalse(retirer.retire(target(plugin), log), "the task is still running");
        assertTrue(kr.hirest.plugman.velocity.testkit.Collect.awaitCleared(java.time.Duration.ofSeconds(20),
            new java.lang.ref.WeakReference<>(new Object())), "a collection has run");

        var verified = new CleanVerifier(cleaners).verify(target(plugin), false, log);
        release.countDown();

        assertTrue(verified.left() >= 1, verified.toString());
        assertEquals(1, log.residues().stream().filter(line -> line.startsWith("residue.executor")).count(), log.residues().toString());
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** A check of the channel initializers over a proxy server made without a constructor, whose server side initializer is given. */
    private ChannelInitializers initializersWith(Object serverSide) throws Exception {
        var server = ProxyWorld.allocate(ProxyJar.type("VelocityServer"));
        var manager = ProxyWorld.allocate(ProxyJar.type("network.ConnectionManager"));
        var serverHolder = ProxyWorld.allocate(ProxyJar.type("network.ServerChannelInitializerHolder"));
        var backendHolder = ProxyWorld.allocate(ProxyJar.type("network.BackendChannelInitializerHolder"));
        set(ProxyJar.type("network.ServerChannelInitializerHolder"), serverHolder, "initializer", serverSide);
        set(ProxyJar.type("network.ConnectionManager"), manager, "serverChannelInitializer", serverHolder);
        set(ProxyJar.type("network.ConnectionManager"), manager, "backendChannelInitializer", backendHolder);
        set(ProxyJar.type("VelocityServer"), server, "cm", manager);
        return new ChannelInitializers(world.internals, (com.velocitypowered.api.proxy.ProxyServer) server);
    }

    @Test
    void aChannelInitializerOfTheTargetIsReportedAndNeverRemoved() throws Exception {
        var plugin = world.load("target");
        var initializer = world.call(plugin, "initializer");
        var cleaners = Cleaners.create(world.internals, world.server).withInitializers(initializersWith(initializer));
        var log = ProxyWorld.log();

        var verified = new CleanVerifier(cleaners).verify(target(plugin), false, log);

        assertTrue(log.residues().contains("residue.channel-initializer[tp.Init]"), log.residues().toString());
        assertTrue(verified.left() >= 1, verified.toString());
        assertEquals(1, cleaners.initializers().remaining(plugin.instance().getClass().getClassLoader()), "it is still there");
    }

    @Test
    void leftoversOfEveryKindAreFoundAndRemovedAndASecondRecountIsClean() throws Exception {
        var plugin = world.load("target");
        world.call(plugin, "listen");
        world.call(plugin, "simple", true, "vone", "vtwo");
        world.call(plugin, "brigadier", false, "vthree");
        world.call(plugin, "later");
        world.call(plugin, "fireOwn");
        world.call(plugin, "driver");
        var cleaners = Cleaners.create(world.internals, world.server);
        var verifier = new CleanVerifier(cleaners);
        var target = target(plugin);
        assertEquals(1, world.internals.plugins().loaders().stream().filter(loader -> loader == target.loader()).count());

        var log = ProxyWorld.log();
        var verified = verifier.verify(target, false, log);

        assertTrue(verified.found() >= 10, verified.toString());
        assertEquals(0, verified.left());
        assertFalse(verified.registered());
        assertFalse(verified.loaderListed());
        assertEquals(List.of(), log.residues());
        Set<String> kinds = log.counts().stream().map(CleanCount::what).collect(Collectors.toSet());
        assertTrue(kinds.containsAll(Set.of("commands", "listeners", "tasks", "event-caches", "plugin-list", "loaders", "jdbc-drivers")), kinds.toString());
        assertEquals(0, cleaners.commands().remaining(target));
        assertEquals(0, cleaners.listeners().remaining(target));
        assertEquals(0, cleaners.tasks().remaining(target));

        var again = verifier.verify(target, false, ProxyWorld.log());
        assertEquals(0, again.found());
        assertEquals(0, again.left());
    }
}
