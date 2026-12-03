package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.platform.Encoded;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.util.BlockVector;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaperStateTypesTest {
    private static final NamespacedKey OVERWORLD = NamespacedKey.minecraft("overworld");

    /** A world that only knows its key; the rest of the interface is never called. */
    private static final World WORLD = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
        (proxy, method, args) -> switch (method.getName()) {
            case "getKey" -> OVERWORLD;
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "world";
            default -> throw new UnsupportedOperationException(method.getName());
        });

    private final PaperStateTypes types = new PaperStateTypes(key -> OVERWORLD.equals(key) ? WORLD : null);

    private Object roundTrip(Object value) {
        var encoded = types.encode(value).orElseThrow();
        return types.decode(encoded);
    }

    @Test
    void locationIsStoredAsWorldKeyAndNumbers() {
        var location = new Location(WORLD, 1.5, 64, -3.25, 90f, -10f);
        var encoded = types.encode(location).orElseThrow();
        assertEquals("location", encoded.type());
        assertEquals(Map.of("world", "minecraft:overworld", "x", 1.5, "y", 64.0, "z", -3.25, "yaw", 90f, "pitch", -10f), encoded.payload());
        assertEquals(location, types.decode(encoded));
        assertEquals(new Location(null, 1, 2, 3), roundTrip(new Location(null, 1, 2, 3)));
    }

    @Test
    void aLocationWhoseWorldIsGoneIsRefusedLoudly() {
        var encoded = new Encoded("location", Map.of("world", "minecraft:gone", "x", 0.0, "y", 0.0, "z", 0.0, "yaw", 0f, "pitch", 0f));
        var e = assertThrows(IllegalStateException.class, () -> types.decode(encoded));
        assertEquals("world minecraft:gone is not loaded", e.getMessage());
    }

    @Test
    void vectorsBoxesKeysAndColorsKeepTheirExactType() {
        assertEquals(new Vector(1, 2, 3), roundTrip(new Vector(1, 2, 3)));
        assertEquals(Vector.class, roundTrip(new Vector(1, 2, 3)).getClass());
        assertEquals(BlockVector.class, roundTrip(new BlockVector(1, 2, 3)).getClass());
        assertEquals(new BoundingBox(0, 1, 2, 3, 4, 5), roundTrip(new BoundingBox(0, 1, 2, 3, 4, 5)));
        assertEquals(new NamespacedKey("plugin", "thing"), roundTrip(new NamespacedKey("plugin", "thing")));
        assertEquals("namespaced-key", types.encode(OVERWORLD).orElseThrow().type());
        var plain = Key.key("adventure", "key");
        assertEquals("key", types.encode(plain).orElseThrow().type());
        assertEquals(plain, roundTrip(plain));
        assertEquals(Color.fromARGB(0x80102030), roundTrip(Color.fromARGB(0x80102030)));
    }

    @Test
    void componentIsGsonJson() {
        var component = Component.text("hello", NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/say hi"));
        var encoded = types.encode(component).orElseThrow();
        assertEquals("component", encoded.type());
        assertInstanceOf(String.class, encoded.payload());
        var back = (Component) types.decode(encoded);
        assertEquals(component, back);
        assertEquals(Component.text("plain"), roundTrip(Component.text("plain")));
    }

    @Test
    void payloadsAreMadeOfJdkTypesOnly() {
        for (Object value : new Object[] {new Location(WORLD, 1, 2, 3), new Vector(1, 2, 3), new BoundingBox(0, 0, 0, 1, 1, 1),
            OVERWORLD, Color.RED, Component.text("x")}) {
            var payload = types.encode(value).orElseThrow().payload();
            assertTrue(types.isServerClass(payload.getClass()), payload.getClass().getName());
            if (payload instanceof Map<?, ?> map) {
                map.forEach((k, v) -> {
                    assertEquals(String.class, k.getClass());
                    assertTrue(v instanceof String || v instanceof Double || v instanceof Float, String.valueOf(v));
                });
            }
        }
    }

    @Test
    void otherObjectsAreNotEncoded() {
        assertTrue(types.encode(null).isEmpty());
        assertTrue(types.encode("text").isEmpty());
        assertTrue(types.encode(WORLD).isEmpty(), "a world must be stored by name");
        assertTrue(types.encode(List.of()).isEmpty());
    }

    @Test
    void badPayloadsAndUnknownTypesAreIllegalArguments() {
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("nothing", "x")));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("vector", "not a map")));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("vector", Map.of("x", 1.0))));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("color", "red")));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("namespaced-key", "Not A Key")));
    }

    @Test
    void serverClassesAreThoseOfTheApiTheLibrariesAndTheJdk() {
        assertTrue(types.isServerClass(String.class));
        assertTrue(types.isServerClass(Location.class));
        assertTrue(types.isServerClass(Component.class));
        assertTrue(types.isServerClass(org.bukkit.Material.class));
    }

    @Test
    void aClassOfAnotherLoaderIsNotAServerClass() throws Exception {
        var location = PaperStateTypesTest.class.getProtectionDomain().getCodeSource().getLocation();
        try (var foreign = new java.net.URLClassLoader(new java.net.URL[] {location}, ClassLoader.getPlatformClassLoader())) {
            var copy = Class.forName(PaperStateTypesTest.class.getName(), false, foreign);
            assertFalse(types.isServerClass(copy));
            assertTrue(types.isServerClass(PaperStateTypesTest.class), "the test runs on the same loader as the API");
        }
    }
}
