package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.leak.GcSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Real collections in the test JVM: the vault, its writers and readers, the exceptions of rejected puts and the logged
 * reasons are all kept strongly here, and the class loaders of the plugins must still be freed.
 */
class StateNoPinTest {
    private static final Duration WAIT = Duration.ofSeconds(30);

    @TempDir
    static Path classes;
    static PluginFixture plugins;
    private final StateFixture fx = new StateFixture();
    private final List<Throwable> kept = new ArrayList<>();

    @BeforeAll
    static void compilePlugin() throws IOException, URISyntaxException {
        plugins = PluginFixture.compile(classes);
    }

    private WeakReference<ClassLoader> rejectedPut(String what, StateVault.Writer writer) throws Exception {
        var plugin = plugins.start();
        try {
            plugin.save(writer, plugin.make(what));
            fail(what + " should have been rejected");
        } catch (StateRejectedException e) {
            kept.add(e);
        }
        return plugin.loader();
    }

    private WeakReference<ClassLoader> acceptedPut(StateVault.Writer writer) throws Exception {
        var plugin = plugins.start();
        plugin.save(writer, plugin.make("plain"));
        return plugin.loader();
    }

    @Test
    void rejectedPutsKeepNeitherTheObjectNorItsClassNorItsLoader() throws Exception {
        var writer = fx.open();
        var loaders = new ArrayList<WeakReference<ClassLoader>>();
        for (var what : List.of("data", "enum", "anonymous-map", "lambda", "nested", "big-decimal", "list-subclass", "enum-key"))
            loaders.add(rejectedPut(what, writer));
        assertTrue(GcSupport.awaitCleared(WAIT, loaders), "a rejected put pinned a plugin class loader");
        assertEquals(8, kept.size());
        assertEquals(8, fx.logged.size());
    }

    @Test
    void anAcceptedValueIsACopyOfJdkObjectsSoThePluginLoaderIsFreedWhileTheStateIsHeld() throws Exception {
        var writer = fx.open();
        var loader = acceptedPut(writer);
        var reader = fx.seal();
        assertTrue(GcSupport.awaitCleared(WAIT, loader), "the vault pinned the plugin class loader");
        assertEquals(List.of("a", "b"), reader.get("k").orElseThrow());
        assertNotNull(fx.vault.reader(StateFixture.PLUG).orElseThrow().get("k"));
    }

    @Test
    void closeAfterTheLoaderIsGoneStillLeavesNothing() throws Exception {
        var writer = fx.open();
        var loader = acceptedPut(writer);
        var rejected = rejectedPut("data", writer);
        fx.vault.seal();
        fx.vault.close(StateFixture.OP);
        assertTrue(GcSupport.awaitCleared(WAIT, loader, rejected));
        assertThrows(IllegalStateException.class, () -> writer.put("k", 1));
        assertTrue(fx.vault.reader(StateFixture.PLUG).isEmpty());
    }
}
