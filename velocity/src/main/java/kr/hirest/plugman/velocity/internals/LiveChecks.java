package kr.hirest.plugman.velocity.internals;

import com.velocitypowered.api.proxy.ProxyServer;

import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The checks of the self-check that need the running proxy: it is a 4.3 build, this plugin's class loader is one of the
 * {@code PluginClassLoader.loaders}, and the virtual {@code velocity} plugin has an executor. Reads only. By reflection
 * and strings, so no handle class is loaded.
 */
final class LiveChecks {
    static final String PREFIX = "com.velocitypowered.proxy.";
    static final String LINE = "4.3.";

    private LiveChecks() {
    }

    /** Problems of the running proxy, all of them required. Empty when it is fine. */
    static List<String> run(ProxyServer server, ClassLoader proxy, ClassLoader own) {
        var problems = new ArrayList<String>();
        version(server.getVersion().getVersion()).ifPresent(problems::add);
        loaders(proxy, own).ifPresent(problems::add);
        velocityExecutor(server).ifPresent(problems::add);
        return problems;
    }

    static Optional<String> version(String version) {
        if (version != null && version.startsWith(LINE)) return Optional.empty();
        return Optional.of("functional: the proxy version is " + version + ", PlugManX Velocity is made for " + LINE + "x");
    }

    /** Whether {@code own} is registered in {@code PluginClassLoader.loaders}, which is how the plugins find each other's classes. */
    static Optional<String> loaders(ClassLoader proxy, ClassLoader own) {
        var name = PREFIX + "plugin.PluginClassLoader";
        try {
            var type = Class.forName(name, false, proxy);
            if (!type.isInstance(own)) {
                return Optional.of("functional: PlugManX is loaded by " + own.getClass().getName() + ", expected " + name);
            }
            var set = (Set<?>) MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                .findStaticVarHandle(type, "loaders", Set.class).get();
            if (set.contains(own)) return Optional.empty();
            return Optional.of("functional: " + name + "#loaders does not contain the class loader of PlugManX");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return Optional.of("functional: " + name + "#loaders cannot be read (" + e + ")");
        }
    }

    static Optional<String> velocityExecutor(ProxyServer server) {
        try {
            var velocity = server.getPluginManager().getPlugin("velocity");
            if (velocity.isEmpty()) return Optional.of("functional: getPlugin(\"velocity\") is empty");
            if (velocity.get().getExecutorService() == null) return Optional.of("functional: getPlugin(\"velocity\") has no executor");
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.of("functional: getPlugin(\"velocity\") failed (" + e + ")");
        }
    }
}
