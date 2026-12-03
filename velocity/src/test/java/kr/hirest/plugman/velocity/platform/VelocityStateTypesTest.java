package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.platform.Encoded;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityStateTypesTest {
    private final VelocityStateTypes types = new VelocityStateTypes();

    @Test
    void keysAndComponentsComeBackEqual() {
        for (var value : new Object[] {Key.key("a", "b"), Component.text("x", NamedTextColor.RED).append(Component.text("y"))}) {
            var encoded = types.encode(value).orElseThrow();
            assertTrue(encoded.payload() instanceof String);
            assertEquals(value, types.decode(encoded));
        }
    }

    @Test
    void everythingElseIsNotOnTheList() {
        assertEquals(Optional.empty(), types.encode(null));
        assertEquals(Optional.empty(), types.encode(new Thread()));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("world", "x")));
        assertThrows(IllegalArgumentException.class, () -> types.decode(new Encoded("key", 5)));
    }

    @Test
    void aClassOfAPluginIsNoProxyClass() throws Exception {
        assertTrue(types.isServerClass(String.class));
        assertTrue(types.isServerClass(Component.class));
        var here = VelocityStateTypesTest.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader = new URLClassLoader(new URL[] {here}, ClassLoader.getPlatformClassLoader())) {
            assertFalse(types.isServerClass(loader.loadClass("kr.hirest.plugman.velocity.testkit.BaseEvent")));
        }
    }
}
