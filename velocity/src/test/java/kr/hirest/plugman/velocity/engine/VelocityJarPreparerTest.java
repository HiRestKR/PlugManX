package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.Test;

import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityJarPreparerTest extends EngineTest {
    private static URLClassLoader loader(VelocityPreparedJar prepared) {
        var contents = prepared.take();
        return contents.loader();
    }

    @Test
    void preparingChangesNothingInTheProxyAndLoadsNoClass() throws Exception {
        var before = world.snapshot();
        var prepared = world.prepare(EnginePlugins.jar(dir, "target"));

        assertEquals(before, world.snapshot());
        assertEquals(new PluginId("target"), prepared.descriptor().id());
        var loader = loader(prepared);
        try (loader) {
            assertNull(world.proxy.internals.plugins().findLoadedClass(loader, EnginePlugins.MAIN));
            assertTrue(EngineProbe.trace().isEmpty());
        }
    }

    @Test
    void discardClosesTheLoaderExactlyOnce() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        var prepared = world.prepare(jar);
        world.preparer.discard(prepared);

        assertThrows(IllegalStateException.class, () -> world.preparer.discard(prepared));
        assertThrows(IllegalStateException.class, () -> world.load(prepared, new RecordedScopes()));
        Files.delete(jar);
    }

    @Test
    void aForeignPreparedJarIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> world.preparer.discard(new kr.hirest.plugman.core.platform.PreparedJar() {
            @Override
            public Path jar() {
                return dir;
            }

            @Override
            public kr.hirest.plugman.core.platform.JarDescriptor descriptor() {
                return null;
            }
        }));
    }

    private void refused(Path jar, String text) throws Exception {
        var before = world.snapshot();
        var thrown = assertThrows(EngineException.class, () -> world.preparer.prepare(jar));
        assertEquals(Step.PREPARE, thrown.step());
        assertEquals(Left.INTACT, thrown.left());
        assertTrue(thrown.getMessage().contains(text), thrown.getMessage());
        assertEquals(before, world.snapshot());
        if (Files.exists(jar)) Files.delete(jar);
    }

    @Test
    void whatTheJarAloneDecidesIsRefusedAndNothingStaysOpen() throws Exception {
        refused(dir.resolve("gone.jar"), "gone.jar");
        Files.writeString(dir.resolve("text.jar"), "no jar");
        refused(dir.resolve("text.jar"), "ZipException");
        refused(TestJars.jar(dir.resolve("empty.jar"), Map.of("a.txt", new byte[1])), "velocity-plugin.json");
        refused(TestJars.plugin(dir, "nomain.jar", "nomain", "ep.Nowhere", Map.of()), "ep.Nowhere");
        refused(TestJars.plugin(dir, "json.jar", "json", "a.A", Map.of("velocity-plugin.json", "{".getBytes(StandardCharsets.UTF_8))), "velocity-plugin.json");
        var newer = TestJars.empty("a.A");
        newer[7] = (byte) (Runtime.version().feature() + 45);
        refused(TestJars.plugin(dir, "newer.jar", "newer", "a.A", Map.of("a/A.class", newer)), "reason.class-version");
    }

    @Test
    void aDamagedEntryIsRefused() throws Exception {
        var jar = EnginePlugins.jar(dir, "target");
        var bytes = Files.readAllBytes(jar);
        var crc = new byte[] {'P', 'K', 1, 2};
        var last = -1;
        for (var i = 0; i < bytes.length - 4; i++) {
            if (bytes[i] == crc[0] && bytes[i + 1] == crc[1] && bytes[i + 2] == crc[2] && bytes[i + 3] == crc[3]) last = i;
        }
        bytes[last + 16] ^= 1;
        Files.write(jar, bytes);
        refused(jar, "engine.proxy.damaged-entry");
    }

    @Test
    void thePreparedJarHasItsFileOpen() throws Exception {
        var prepared = world.prepare(EnginePlugins.jar(dir, "target"));
        try (var loader = loader(prepared)) {
            assertNotNull(loader.findResource("velocity-plugin.json"));
        }
        assertThrows(IllegalStateException.class, prepared::take);
    }
}
