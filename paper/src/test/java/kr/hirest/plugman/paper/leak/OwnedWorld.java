package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/**
 * One throw-away class loader that defines every {@link Owned} class, and the ticket that names it weakly. A test that
 * checks collection must not keep an instance of this class. The ticket names a real jar that lists the {@link Owned}
 * classes, as the jar of the unloaded plugin does.
 */
final class OwnedWorld {
    private static final Path JAR = makeJar();

    final IsolatedLoader loader = new IsolatedLoader(Owned.ALL);

    /** A jar with a descriptor and the classes {@code Owned$Parker} and {@code Owned$Runner}, as the file of the old plugin. */
    static Path jar() {
        return JAR;
    }

    private static Path makeJar() {
        try {
            var file = Files.createTempFile("plugman-leak-", ".jar");
            file.toFile().deleteOnExit();
            try (var out = new JarOutputStream(Files.newOutputStream(file))) {
                out.putNextEntry(new JarEntry("plugin.yml"));
                out.write(("name: Target\nmain: " + Owned.Parker.class.getName() + "\n").getBytes(StandardCharsets.UTF_8));
                for (var type : List.of(Owned.Parker.class, Owned.Runner.class)) {
                    out.putNextEntry(new JarEntry(type.getName().replace('.', '/') + ".class"));
                }
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    UnloadTicket ticket() {
        return ticket(JAR, loader);
    }

    /** A ticket whose jar is gone. */
    UnloadTicket ticketWithoutJar() {
        return ticket(Path.of("no-such-plugin.jar"), loader);
    }

    static UnloadTicket ticket(Path jar, ClassLoader loader) {
        return new UnloadTicket(new PluginId("Target"), "1.0", jar, List.of(new WeakReference<>(loader)), List.of(), List.of());
    }

    /** A new object of the fixture class as the loader defines it. */
    Object make(Class<?> fixture) {
        return loader.instance(fixture);
    }

    /** A plugin whose class is a proxy class that the loader defines; it compares by identity. */
    Plugin plugin(String name) {
        return proxyPlugin(loader, name);
    }

    /** A plugin of the same name that belongs to nobody in particular. */
    static Plugin outsider(String name) {
        return proxyPlugin(OwnedWorld.class.getClassLoader(), name);
    }

    private static Plugin proxyPlugin(ClassLoader definedBy, String name) {
        return (Plugin) Proxy.newProxyInstance(definedBy, new Class<?>[]{Plugin.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "isEnabled" -> true;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "Plugin(" + name + ")";
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }
}
