package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.GentleUnload;
import bukkit.com.rylinaux.plugman.api.HandedState;
import bukkit.com.rylinaux.plugman.api.PlugManAPI;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import bukkit.com.rylinaux.plugman.api.StateKeeper;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.api.DisableCleanup;
import kr.hirest.plugman.paper.api.ServerStub;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static kr.hirest.plugman.paper.PaperHooksRig.done;
import static kr.hirest.plugman.paper.PaperHooksRig.members;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real collections in the test JVM. A throw-away plugin (its plugin object, gentle unload and state keeper all come from a class
 * loader of their own) registers at the API, is asked, saves state and is disabled; the rig, the vault, the link, the events and
 * the handed state stay strongly held by the test, and the loader must still be freed. Without the removal at the disable event
 * the first test fails, which is the check that this test sees a pin at all.
 */
class PaperHooksNoPinTest {
    private static final Duration WAIT = Duration.ofSeconds(40);
    private static final String SOURCE = """
        package plug;

        import bukkit.com.rylinaux.plugman.api.GentleUnload;
        import bukkit.com.rylinaux.plugman.api.StateKeeper;
        import java.lang.reflect.InvocationHandler;
        import java.lang.reflect.Method;
        import java.lang.reflect.Proxy;
        import java.util.ArrayList;
        import java.util.List;
        import org.bukkit.plugin.Plugin;

        public final class Make {
            private static final class Handler implements InvocationHandler {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    return switch (method.getName()) {
                        case "getName" -> "Throwaway";
                        case "hashCode" -> 7;
                        case "equals" -> proxy == args[0];
                        case "isEnabled" -> true;
                        default -> null;
                    };
                }
            }

            public static Object[] make() {
                Plugin plugin = (Plugin) Proxy.newProxyInstance(Make.class.getClassLoader(), new Class<?>[]{Plugin.class}, new Handler());
                // Like real plugin code, both refer to their plugin, so the weak key alone would never let go of it.
                GentleUnload gentle = () -> plugin.isEnabled();
                StateKeeper keeper = out -> out.put(plugin.getName(), new ArrayList<>(List.of(1, 2, 3)));
                return new Object[]{plugin, gentle, keeper};
            }
        }
        """;

    @TempDir
    static Path classes;
    private final List<Object> kept = new ArrayList<>();
    private PaperHooksRig rig;

    @BeforeAll
    static void compile() throws IOException {
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var source = new SimpleJavaFileObject(URI.create("string:///plug/Make.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return SOURCE;
            }
        };
        var options = List.of("-d", classes.toString(), "-classpath", System.getProperty("java.class.path"), "-proc:none");
        if (!ToolProvider.getSystemJavaCompiler().getTask(null, null, diagnostics, options, null, List.of(source)).call())
            throw new IOException("the throw-away plugin does not compile: " + diagnostics.getDiagnostics().stream().map(Diagnostic::toString).toList());
    }

    @BeforeEach
    void open() {
        rig = new PaperHooksRig();
    }

    @AfterEach
    void close() {
        rig.close();
    }

    /** One life of the throw-away plugin; everything of it that this method holds is gone when it returns. */
    private WeakReference<ClassLoader> lifeOfAPlugin(boolean disabled, boolean prune) throws Exception {
        rig.prune.set(prune);
        var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, PaperHooksNoPinTest.class.getClassLoader());
        var made = (Object[]) loader.loadClass("plug.Make").getMethod("make").invoke(null);
        var plugin = (Plugin) made[0];
        assertTrue(PlugManAPI.pleaseAddMeToGentleUnload(plugin, (GentleUnload) made[1]));
        assertTrue(PlugManAPI.registerStateKeeper(plugin, (StateKeeper) made[2]));
        assertTrue(rig.hooks.askUnload(new PluginId("Throwaway")).isEmpty(), "asked, and it agrees");
        var group = members("Throwaway", "1");
        var id = rig.start(Op.RELOAD, group);
        HandedState handed = PlugManAPI.handedState(plugin).orElseThrow();
        assertEquals(List.of(1, 2, 3), handed.get("Throwaway").orElseThrow());
        kept.add(handed);
        kept.add(rig.end(id, done(Op.RELOAD, group)));
        if (disabled) ServerStub.disable(plugin, new DisableCleanup());
        return new WeakReference<>(loader);
    }

    @Test
    void aDisabledPluginDoesNotPinItsLoaderThroughAnythingPlugManXHolds() throws Exception {
        var loader = lifeOfAPlugin(true, false);
        assertTrue(PlugManAPI.getGentleUnloads().isEmpty());
        assertTrue(PlugManBridge.stateKeepers().isEmpty());
        assertTrue(Collect.awaitCleared(WAIT, loader), "something of PlugManX still holds the plugin");
        assertEquals(2, rig.events.size(), "the events were kept the whole time");
    }

    @Test
    void withoutTheRemovalTheLoaderStaysPinnedWhichIsWhatTheOtherTestWouldCatch() throws Exception {
        var loader = lifeOfAPlugin(false, false);
        assertFalse(Collect.awaitCleared(Duration.ofSeconds(3), loader));
        ServerStub.disable(PlugManBridge.stateKeepers().keySet().iterator().next(), new DisableCleanup());
        assertTrue(Collect.awaitCleared(WAIT, loader), "the removal at the disable event frees it");
    }

    @Test
    void aPluginTheServerNoLongerListsIsFreedByTheEndOfTheNextOperation() throws Exception {
        var loader = lifeOfAPlugin(false, true);
        rig.hooks.after(done(Op.RELOAD, Map.of()));
        assertTrue(Collect.awaitCleared(WAIT, loader), "the clean-up at the end of an operation frees a plugin that was never disabled");
    }

    /** Makes the JVM collect class loaders without asking for a collection: filling the heap starts one that unloads classes. */
    private static final class Collect {
        private static boolean awaitCleared(Duration limit, WeakReference<?> reference) throws InterruptedException {
            var deadline = System.nanoTime() + limit.toNanos();
            while (reference.get() != null) {
                if (System.nanoTime() > deadline) return false;
                var held = new ArrayList<byte[]>();
                try {
                    for (var i = 0; i < 128; i++) held.add(new byte[8 << 20]);
                } catch (OutOfMemoryError full) {
                    // Intended: a full heap is what makes the collector unload classes. Nothing here depends on the error.
                } finally {
                    held.clear();
                }
                Thread.sleep(20);
            }
            return true;
        }
    }
}
