package kr.hirest.plugman.velocity.internals;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The registry swap on a real {@code VelocityPluginManager} and {@code VelocityChannelRegistrar} (skipped without the proxy jar). */
class RegistriesTest {
    private static final Class<?> SYNCHRONIZED = Collections.synchronizedMap(new IdentityHashMap<>()).getClass();

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    private final Object instance = new Object();
    private PluginManager manager;
    private ChannelRegistrar registrar;
    private VelocityInternals internals;

    private void setUp() throws Exception {
        manager = ProxyJar.pluginManager();
        registrar = ProxyJar.registrar();
        internals = VelocityInternals.resolve(ProxyJar.loader());
        internals.plugins().registerPlugin(manager, new Fakes.Container("one", instance));
        internals.plugins().registerPlugin(manager, new Fakes.Container("two", new Object()));
        registrar.register(MinecraftChannelIdentifier.create("one", "chan"));
    }

    @Test
    void swapsTheCollectionsKeepsTheContentAndClearsTheOldOnes() throws Exception {
        setUp();
        var plugins = internals.plugins();
        var oldById = plugins.pluginsById(manager);
        var oldInstances = plugins.pluginInstances(manager);
        var oldPlugins = plugins.plugins(manager);
        var oldIds = internals.packets().identifierMap(registrar);
        assertEquals(2, oldById.size());

        var result = ConcurrentRegistries.install(internals, manager, registrar);

        assertTrue(result.ok(), result.problems().toString());
        assertEquals(List.of(), result.notSwapped());
        assertSame(SYNCHRONIZED, plugins.pluginsById(manager).getClass());
        assertSame(SYNCHRONIZED, plugins.pluginInstances(manager).getClass());
        assertTrue(plugins.plugins(manager) instanceof CopyOnWriteArraySet<?>);
        assertTrue(oldIds instanceof ConcurrentHashMap<?, ?>);
        assertTrue(oldById.isEmpty() && oldInstances.isEmpty() && oldPlugins.isEmpty(), "old collections are cleared");
        assertSame(oldIds, internals.packets().identifierMap(registrar), "the registrar already has a concurrent map: kept");
        assertEquals(List.of("one", "two"), manager.getPlugins().stream().map(c -> c.getDescription().getId()).toList());
        assertTrue(manager.getPlugin("two").isPresent());
        assertSame(instance, manager.fromInstance(instance).orElseThrow().getInstance().orElseThrow());
        assertTrue(internals.packets().identifierMap(registrar).containsKey("one:chan"));
    }

    @Test
    void aSecondInstallChangesNothing() throws Exception {
        setUp();
        assertTrue(ConcurrentRegistries.install(internals, manager, registrar).ok());
        var byId = internals.plugins().pluginsById(manager);
        var ids = internals.packets().identifierMap(registrar);
        var again = ConcurrentRegistries.install(internals, manager, registrar);
        assertTrue(again.ok());
        assertSame(byId, internals.plugins().pluginsById(manager));
        assertSame(ids, internals.packets().identifierMap(registrar));
        assertEquals(2, manager.getPlugins().size());
    }

    @Test
    void readersAndAWriterNeverMissAPluginOrSeeAConcurrentModification() throws Exception {
        setUp();
        assertTrue(ConcurrentRegistries.install(internals, manager, registrar).ok());
        var plugins = internals.plugins();
        var stop = new AtomicBoolean();
        var misses = new LongAdder();
        var concurrent = new LongAdder();
        var other = new LongAdder();
        var rounds = new LongAdder();
        var writer = Thread.ofPlatform().daemon().start(() -> {
            long n = 0;
            while (!stop.get()) {
                var container = new Fakes.Container("dummy" + (n++ % 4), new Object());
                plugins.pluginsById(manager).put(container.getDescription().getId(), container);
                plugins.pluginInstances(manager).put(container.getInstance().orElseThrow(), container);
                plugins.plugins(manager).add(container);
                plugins.pluginsById(manager).remove(container.getDescription().getId());
                plugins.pluginInstances(manager).remove(container.getInstance().orElseThrow());
                plugins.plugins(manager).remove(container);
            }
        });
        var readers = java.util.stream.IntStream.range(0, 3).mapToObj(i -> Thread.ofPlatform().daemon().start(() -> {
            while (!stop.get()) {
                try {
                    var length = 0;
                    for (var container : manager.getPlugins()) length += container.getDescription().getId().length();
                    var byId = plugins.pluginsById(manager);
                    synchronized (byId) {
                        for (var container : byId.values()) length += container.getDescription().getId().length();
                    }
                    if (length == 0 || manager.getPlugin("one").isEmpty() || manager.fromInstance(instance).isEmpty()) misses.increment();
                    rounds.increment();
                } catch (ConcurrentModificationException e) {
                    concurrent.increment();
                } catch (RuntimeException e) {
                    other.increment();
                }
            }
        })).toList();
        Thread.sleep(1000);
        stop.set(true);
        writer.join(60_000);
        for (var reader : readers) reader.join(60_000);
        assertTrue(rounds.sum() > 100, "readers ran: " + rounds.sum());
        assertEquals(0, concurrent.sum(), "ConcurrentModificationException");
        assertEquals(0, misses.sum(), "a registered plugin was not found");
        assertEquals(0, other.sum(), "other exceptions");
    }

    @Test
    void anIterationOfTheProxysOwnMapFailsWhenAWriterChangesItInTheMiddleAndTheSwappedSetDoesNot() throws Exception {
        setUp();
        var plugins = internals.plugins();
        var original = plugins.pluginsById(manager);
        assertTrue(original.size() >= 2);
        assertTrue(failsInTheMiddle(original), "control: the proxy's own map fails when it is changed during an iteration");

        assertTrue(ConcurrentRegistries.install(internals, manager, registrar).ok());
        assertTrue(!failsInTheMiddle(plugins.plugins(manager)), "the copy-on-write set never fails");
    }

    /** Iterates `collection`, lets another thread add and remove an entry after the first element, and finishes the iteration. */
    private static boolean failsInTheMiddle(java.util.Map<String, PluginContainer> map) throws Exception {
        return failsInTheMiddle(map.values(), () -> {
            map.put("middle", new Fakes.Container("middle", new Object()));
            map.remove("middle");
        });
    }

    private static boolean failsInTheMiddle(java.util.Collection<PluginContainer> collection) throws Exception {
        return failsInTheMiddle(collection, () -> {
            collection.add(new Fakes.Container("middle", new Object()));
            collection.removeIf(c -> c.getDescription().getId().equals("middle"));
        });
    }

    private static boolean failsInTheMiddle(java.util.Collection<PluginContainer> collection, Runnable change) throws Exception {
        var first = new java.util.concurrent.CountDownLatch(1);
        var changed = new java.util.concurrent.CountDownLatch(1);
        var failed = new AtomicBoolean();
        var reader = Thread.ofPlatform().daemon().start(() -> {
            try {
                for (var ignored : collection) {
                    first.countDown();
                    changed.await();
                }
            } catch (ConcurrentModificationException e) {
                failed.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        first.await();
        change.run();
        changed.countDown();
        reader.join(60_000);
        return failed.get();
    }
}
