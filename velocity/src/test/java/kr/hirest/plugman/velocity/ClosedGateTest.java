package kr.hirest.plugman.velocity;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.command.CommandManager;
import kr.hirest.plugman.velocity.testkit.Fakes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** On a proxy whose self-check fails PlugManX starts without linking its engine, its cleaners or the internals. */
class ClosedGateTest {
    private static final String ROOT = "kr.hirest.plugman.velocity.";

    private static final class Recording extends URLClassLoader {
        final List<String> defined = new ArrayList<>();

        Recording(URL classes, ClassLoader parent) {
            super(new URL[] {classes}, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(ROOT)) return super.loadClass(name, resolve);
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
    }

    @Test
    void theEngineIsNotLinked(@TempDir Path dir) throws Exception {
        var base = Fakes.server("9.9", new Fakes.Manager(), null);
        var commands = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {CommandManager.class}, (proxy, method, args) -> null);
        var events = Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {com.velocitypowered.api.event.EventManager.class}, (proxy, method, args) -> null);
        var server = (ProxyServer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ProxyServer.class},
            (proxy, method, args) -> method.getName().equals("getCommandManager") ? commands : method.getName().equals("getEventManager") ? events : Proxy.getInvocationHandler(base).invoke(proxy, method, args));
        var location = PlugManVelocity.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader = new Recording(location, getClass().getClassLoader())) {
            var main = loader.loadClass(ROOT + "PlugManVelocity");
            main.getConstructor(ProxyServer.class, Logger.class, Path.class).newInstance(server, LoggerFactory.getLogger("test"), dir.resolve("plugmanvelocity"));
            assertTrue(loader.defined.contains(ROOT + "platform.ClosedEngine"), loader.defined.toString());
            assertEquals(List.of(), loader.defined.stream().filter(name -> name.startsWith(ROOT + "engine.") || name.startsWith(ROOT + "clean.")
                || name.equals(ROOT + "internals.VelocityInternals") || name.endsWith("Handles")).toList());
        }
    }
}
