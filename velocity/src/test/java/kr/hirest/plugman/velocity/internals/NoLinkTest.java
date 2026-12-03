package kr.hirest.plugman.velocity.internals;

import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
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

/** A failing self-check must never define {@link VelocityInternals}, the handle classes or the registry swap. */
class NoLinkTest {
    private static final String PACKAGE = "kr.hirest.plugman.velocity.internals.";
    private static final Set<String> LINKING = Set.of("VelocityInternals", "Handles", "PluginHandles", "EventHandles", "CommandHandles",
        "SchedulerHandles", "PlayerHandles", "PacketHandles", "ConcurrentRegistries");

    /** Defines the classes of the main source set itself and remembers each one. */
    private static final class Recording extends URLClassLoader {
        final List<String> defined = new ArrayList<>();

        Recording(URL classes, ClassLoader parent) {
            super(new URL[] {classes}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("kr.hirest.plugman.velocity.")) return super.loadClass(name, resolve);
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

        /** The self-check of {@code list} and the gate, both loaded through this loader. */
        SelfCheck gate(String list) throws ReflectiveOperationException {
            var parsed = loadClass(PACKAGE + "MemberList").getMethod("parse", String.class).invoke(null, list);
            var check = loadClass(PACKAGE + "VelocitySelfCheck")
                .getMethod("run", ClassLoader.class, List.class, String.class)
                .invoke(null, NoLinkTest.class.getClassLoader(), parsed, "test");
            var server = Fakes.server("4.3.1", new Fakes.Manager(), null);
            var opened = loadClass(PACKAGE + "InternalsGate").getMethod("open", SelfCheck.class, com.velocitypowered.api.proxy.ProxyServer.class, ClassLoader.class)
                .invoke(null, check, server, NoLinkTest.class.getClassLoader());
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
                class kr.hirest.plugman.velocity.internals.fixture.Target
                class com.velocitypowered.proxy.NoSuchThing
                """);
            assertFalse(result.ok());
            assertEquals(List.of("com.velocitypowered.proxy.NoSuchThing: class missing"), result.missingRequired());
            assertEquals(List.of(), loader.linking());
            assertTrue(loader.defined.contains(PACKAGE + "InternalsGate"), loader.defined.toString());
            assertTrue(loader.defined.contains(PACKAGE + "VelocitySelfCheck"), loader.defined.toString());
        }
    }

    @Test
    void whenTheCheckPassesTheHandlesAreLinkedAndTheRegistriesSwapped() throws Exception {
        ProxyJar.require();
        try (var loader = loader()) {
            var manager = ProxyJar.pluginManager();
            var registrar = ProxyJar.registrar();
            var server = Fakes.server("4.3.1", manager, registrar);
            var check = VelocitySelfCheck.run(ProxyJar.loader(), MemberList.standard(), "4.3.1");
            var opened = loader.loadClass(PACKAGE + "InternalsGate").getMethod("open", SelfCheck.class,
                com.velocitypowered.api.proxy.ProxyServer.class, ClassLoader.class).invoke(null, check, server, ProxyJar.loader());
            assertTrue(((Optional<?>) opened.getClass().getMethod("internals").invoke(opened)).isPresent(), "control: the gate opens");
            assertEquals(LINKING.size(), loader.linking().size(), loader.defined.toString());
        }
    }
}
