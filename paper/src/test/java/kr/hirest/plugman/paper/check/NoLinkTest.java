package kr.hirest.plugman.paper.check;

import kr.hirest.plugman.core.platform.SelfCheck;
import org.junit.jupiter.api.Test;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A failing self-check must never define {@link Internals} or the classes that link server internals. */
class NoLinkTest {
    private static final String PACKAGE = "kr.hirest.plugman.paper.check.";
    private static final Set<String> LINKING = Set.of("Internals", "Handles", "PluginLists", "SchedulerInternals",
        "CommandInternals", "ClassLoaderInternals", "RegistryInternals", "PackInternals", "EntityInternals", "MiscInternals");

    /** Defines the classes of the main source set itself and remembers each one. */
    private static final class Recording extends URLClassLoader {
        final List<String> defined = new ArrayList<>();

        Recording(URL classes, ClassLoader parent) {
            super(new URL[] {classes}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("kr.hirest.plugman.paper.")) return super.loadClass(name, resolve);
            synchronized (getClassLoadingLock(name)) {
                var loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                        defined.add(name);
                    } catch (ClassNotFoundException notInMain) {
                        return super.loadClass(name, resolve);
                    }
                }
                if (resolve) resolveClass(loaded);
                return loaded;
            }
        }

        SelfCheck gate(String list) throws ReflectiveOperationException {
            var parsed = loadClass(PACKAGE + "MemberList").getMethod("parse", String.class).invoke(null, list);
            var check = loadClass(PACKAGE + "InternalsSelfCheck")
                .getMethod("run", ClassLoader.class, List.class, String.class)
                .invoke(null, NoLinkTest.class.getClassLoader(), parsed, "test");
            var opened = loadClass(PACKAGE + "InternalsGate").getMethod("open", SelfCheck.class).invoke(null, check);
            var result = (SelfCheck) opened.getClass().getMethod("selfCheck").invoke(opened);
            var internals = (Optional<?>) opened.getClass().getMethod("internals").invoke(opened);
            assertEquals(result.ok(), internals.isPresent());
            return result;
        }

        List<String> linking() {
            return defined.stream().filter(n -> n.startsWith(PACKAGE) && LINKING.contains(n.substring(PACKAGE.length()))).toList();
        }
    }

    private static Recording loader() {
        var location = InternalsGate.class.getProtectionDomain().getCodeSource().getLocation();
        return new Recording(location, NoLinkTest.class.getClassLoader());
    }

    @Test
    void aMissingRequiredMemberLinksNothing() throws Exception {
        try (var loader = loader()) {
            var result = loader.gate("""
                @required
                class org.bukkit.Bukkit
                class io.papermc.paper.NoSuchThing
                """);
            assertFalse(result.ok());
            assertEquals(List.of("io.papermc.paper.NoSuchThing: class missing"), result.missingRequired());
            assertEquals(List.of(), loader.linking());
            assertTrue(loader.defined.contains(PACKAGE + "InternalsGate"), loader.defined.toString());
            assertTrue(loader.defined.contains(PACKAGE + "InternalsSelfCheck"), loader.defined.toString());
        }
    }

    @Test
    void whenTheCheckPassesInternalsAreLinked() throws Exception {
        try (var loader = loader()) {
            var result = loader.gate("@required\nclass org.bukkit.Bukkit\n");
            assertTrue(result.ok());
            assertTrue(loader.linking().contains(PACKAGE + "Internals"), "control: " + loader.defined);
            assertEquals(LINKING.size(), loader.linking().size(), loader.defined.toString());
        }
    }

    /** The main class and everything it touches before the gate is open must link without the engine. */
    @Test
    void theMainClassLinksNoEngineClass() throws Exception {
        try (var loader = loader()) {
            for (var name : List.of("PlugManPaper", "PlugManPaper$Host", "Runtime", "ClosedParts", "PaperPlatform", "PaperPluginInfos", "PaperTasks",
                "RootCommand", "SenderActor", "BukkitServer", "ServerBuild", "ServerHost", "StartupLines", "PaperHooks")) {
                Class.forName("kr.hirest.plugman.paper." + name, true, loader);
            }
            var linked = loader.defined.stream().filter(n -> n.matches("kr\\.hirest\\.plugman\\.paper\\.(engine|wire|clean|command|inspect|link|leak|data|registry|lifecycle)\\..*")).toList();
            assertEquals(List.of(), linked);
            assertEquals(List.of(), loader.linking());
        }
    }
}
