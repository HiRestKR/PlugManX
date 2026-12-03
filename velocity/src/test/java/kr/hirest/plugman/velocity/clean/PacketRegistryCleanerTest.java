package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.network.ProtocolVersion;
import kr.hirest.plugman.velocity.internals.PacketHandles;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The packet registries of the proxy: copy-on-write removal of a plugin's packets and restoring the proxy's own. */
class PacketRegistryCleanerTest extends CleanerTest {
    private static final int ID = 0x5555;

    private PacketHandles packets;
    private PacketRegistryCleaner cleaner;
    private Object play;
    private Object registry;
    private ClassLoader dirty;

    @BeforeEach
    void snapshot() {
        packets = world.internals.packets();
        cleaner = new PacketRegistryCleaner(world.internals);
        cleaner.snapshot(ProxyWorld.log());
        play = Arrays.stream(packets.states()).filter(state -> ((Enum<?>) state).name().equals("PLAY")).findFirst().orElseThrow();
        registry = packets.versions(packets.clientbound(play)).get(ProtocolVersion.MAXIMUM_VERSION);
        assertNotNull(registry);
    }

    @AfterEach
    void restore() {
        if (dirty != null) cleaner.clean(dirty, ProxyWorld.log());
    }

    private void register(Object[] classAndSupplier) throws Exception {
        var mappingType = ProxyJar.type("protocol.StateRegistry$PacketMapping");
        var map = ProxyJar.type("protocol.StateRegistry").getDeclaredMethod("map", int.class, ProtocolVersion.class, boolean.class);
        map.setAccessible(true);
        var mappings = Array.newInstance(mappingType, 1);
        Array.set(mappings, 0, map.invoke(null, ID, ProtocolVersion.MINIMUM_VERSION, false));
        var direction = packets.clientbound(play);
        var register = direction.getClass().getDeclaredMethod("register", Class.class, Supplier.class, mappings.getClass());
        register.setAccessible(true);
        register.invoke(direction, classAndSupplier[0], classAndSupplier[1], mappings);
        dirty = ((Class<?>) classAndSupplier[0]).getClassLoader();
    }

    private Object create(int id) throws Exception {
        return registry.getClass().getMethod("createPacket", int.class).invoke(registry, id);
    }

    @SuppressWarnings("unchecked")
    private Map<Integer, Object> suppliers() {
        return (Map<Integer, Object>) packets.packetIdToSupplier(registry);
    }

    @Test
    void aPluginsPacketLeavesBothMapsThroughNewMapsAndTheProxysOwnStay() throws Exception {
        var plugin = world.load("target");
        register((Object[]) world.call(plugin, "packet"));
        var packet = create(ID);
        assertEquals("tp.Packet", packet.getClass().getName());
        var proxyId = suppliers().keySet().stream().filter(id -> id != ID).findFirst().orElseThrow();
        var before = packets.packetIdToSupplier(registry);
        var loader = plugin.instance().getClass().getClassLoader();
        assertTrue(cleaner.remaining(loader) > 0);

        var log = ProxyWorld.log();
        var removed = cleaner.clean(target(plugin), log);

        assertTrue(removed > 0);
        assertNull(create(ID));
        assertThrows(java.lang.reflect.InvocationTargetException.class, () -> registry.getClass().getMethod("getPacketId", ProxyJar.type("protocol.MinecraftPacket")).invoke(registry, packet));
        assertNotNull(create(proxyId), "the proxy's own packets stay");
        assertNotSame(before, packets.packetIdToSupplier(registry), "never changed in place");
        assertEquals(0, cleaner.remaining(loader));
        assertEquals(0, cleaner.clean(target(plugin), log), "a second pass finds nothing");
        assertEquals(removed, log.counts().getFirst().count());
    }

    @Test
    void aProxyPacketThatThePluginReplacedComesBackFromThePristineCopy() throws Exception {
        var plugin = world.load("target");
        var pluginSupplier = ((Object[]) world.call(plugin, "packet"))[1];
        var proxyId = suppliers().keySet().iterator().next();
        var original = suppliers().get(proxyId);
        suppliers().put(proxyId, pluginSupplier);
        dirty = plugin.instance().getClass().getClassLoader();
        assertSame(pluginSupplier, suppliers().get(proxyId));

        cleaner.clean(target(plugin), ProxyWorld.log());

        assertSame(original, suppliers().get(proxyId));
        assertEquals(0, cleaner.remaining(dirty));
    }

    @SuppressWarnings("unchecked")
    private Map<Object, Integer> classes() {
        return (Map<Object, Integer>) packets.packetClassToId(registry);
    }

    @Test
    void aSupplierOfAnotherPluginAtTheSameIdIsNotOverwrittenByTheProxysCopy() throws Exception {
        var plugin = world.load("target");
        var other = world.load("other");
        var targetClass = ((Object[]) world.call(plugin, "packet"))[0];
        var otherSupplier = ((Object[]) world.call(other, "packet"))[1];
        var proxyId = suppliers().keySet().iterator().next();
        var original = suppliers().get(proxyId);
        suppliers().put(proxyId, otherSupplier);
        classes().put(targetClass, proxyId);
        dirty = plugin.instance().getClass().getClassLoader();
        try {
            cleaner.clean(target(plugin), ProxyWorld.log());

            assertSame(otherSupplier, suppliers().get(proxyId), "the other plugin's supplier is not replaced by the proxy's");
            assertEquals(null, classes().get(targetClass), "the target's own mapping is gone");
        } finally {
            suppliers().put(proxyId, original);
        }
    }

    @Test
    void aProxyWithoutThePacketMembersIsLeftAlone() throws Exception {
        var plugin = world.load("target");
        register((Object[]) world.call(plugin, "packet"));
        var loader = plugin.instance().getClass().getClassLoader();
        var off = new PacketRegistryCleaner(world.internals, java.util.Set.of("it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap#defaultReturnValue"));
        var log = ProxyWorld.log();

        assertEquals(0, off.remaining(loader));
        assertEquals(0, off.clean(loader, log));
        assertEquals(java.util.List.of(), log.residues());
        assertNotNull(create(ID), "nothing was touched");
    }

    @Test
    void theVerifierRemovesPacketsOnlyForAForcedOperation() throws Exception {
        var plugin = world.load("target");
        register((Object[]) world.call(plugin, "packet"));
        var verifier = new CleanVerifier(Cleaners.create(world.internals, world.server));
        var log = ProxyWorld.log();

        verifier.verify(target(plugin), false, log);

        assertTrue(log.residues().stream().anyMatch(line -> line.startsWith("residue.remaining[CLEAN_PACKETS, ")), log.residues().toString());
        assertNotNull(create(ID), "without --force nothing is removed");
        var forced = ProxyWorld.log();
        verifier.verify(target(plugin), true, forced);
        assertNull(create(ID));
        assertTrue(forced.residues().stream().noneMatch(line -> line.contains("CLEAN_PACKETS")), forced.residues().toString());
    }
}
