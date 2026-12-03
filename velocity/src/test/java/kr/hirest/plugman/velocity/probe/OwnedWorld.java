package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** One throw-away class loader that defines every {@link Owned} class, and the ticket that names it weakly with a real jar. */
final class OwnedWorld {
    private static final Path JAR = makeJar();

    final IsolatedLoader loader = new IsolatedLoader(Owned.ALL);

    static Path jar() {
        return JAR;
    }

    private static Path makeJar() {
        try {
            var file = Files.createTempFile("plugman-leak-", ".jar");
            file.toFile().deleteOnExit();
            try (var out = new JarOutputStream(Files.newOutputStream(file))) {
                out.putNextEntry(new JarEntry("velocity-plugin.json"));
                out.write(("{\"id\":\"target\",\"main\":\"" + Owned.Parker.class.getName() + "\"}").getBytes(StandardCharsets.UTF_8));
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

    static UnloadTicket ticket(Path jar, ClassLoader loader) {
        return new UnloadTicket(new PluginId("target"), "1.0", jar, List.of(new WeakReference<>(loader)), List.of(), List.of());
    }

    /** A new object of the fixture class as the loader defines it. */
    Object make(Class<?> fixture) {
        return loader.instance(fixture);
    }
}
