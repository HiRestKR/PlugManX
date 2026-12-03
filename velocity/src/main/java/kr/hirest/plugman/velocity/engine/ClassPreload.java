package kr.hirest.plugman.velocity.engine;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.jar.JarFile;

/** Loads and initialises the classes of a jar, so that nobody waits for it later. Any thread but the engine thread. */
public final class ClassPreload {
    private static final String SUFFIX = ".class";

    /**
     * @param loaded  classes that are ready now
     * @param skipped classes that cannot be used on this proxy, such as those that need an optional member it lacks
     */
    public record Result(int loaded, int skipped) {
    }

    private ClassPreload() {
    }

    /** The classes of the jar that PlugManX itself was loaded from, until {@code stop} says so. */
    public static Result ownJar(BooleanSupplier stop) throws IOException {
        var source = ClassPreload.class.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) throw new IOException("the PlugManX jar is not known");
        try {
            return load(names(Path.of(source.getLocation().toURI())), ClassPreload.class.getClassLoader(), stop);
        } catch (URISyntaxException e) {
            throw new IOException(e);
        }
    }

    /** The binary names of the classes in the jar. */
    static List<String> names(Path jar) throws IOException {
        try (var file = new JarFile(jar.toFile())) {
            return file.stream().map(entry -> entry.getName())
                .filter(name -> name.endsWith(SUFFIX) && !name.startsWith("META-INF/") && !name.endsWith("-info.class"))
                .map(name -> name.substring(0, name.length() - SUFFIX.length()).replace('/', '.'))
                .toList();
        }
    }

    static Result load(List<String> names, ClassLoader loader, BooleanSupplier stop) {
        var loaded = 0;
        var skipped = 0;
        for (var name : names) {
            if (stop.getAsBoolean()) break;
            try {
                Class.forName(name, true, loader);
                loaded++;
            } catch (ClassNotFoundException | LinkageError | RuntimeException unusable) {
                skipped++;
            }
        }
        return new Result(loaded, skipped);
    }
}
