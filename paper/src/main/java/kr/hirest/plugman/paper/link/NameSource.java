package kr.hirest.plugman.paper.link;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Where the {@link ClassIndex} reads entry names from. The engine hands over what the class loader itself holds, because the
 * file on disk may no longer be the one the loader reads: {@link #of(JarFile)} for the jar a plugin loader has open
 * ({@code PluginClassLoader#jar}, {@code PaperSimplePluginClassLoader#jar}), {@link #of(Path, long, long)} for a library jar
 * that is known only by its path, with the size and modification time it had when it was loaded.
 */
public interface NameSource {
    /**
     * Calls {@code sink} with every file name, as a path with slashes, or none of them when the source cannot be read in full.
     *
     * @throws IOException the source cannot be read, or is not the one that was loaded
     */
    void entries(Consumer<String> sink) throws IOException;

    /**
     * The entries of a jar that a class loader has open. The listing is taken while holding the jar's own monitor, as the
     * zip implementation does for its own reads, and the jar stays open. A closed jar cannot be read.
     */
    static NameSource of(JarFile jar) {
        return sink -> {
            List<String> names = new ArrayList<>();
            try {
                synchronized (jar) {
                    for (var entry : Collections.list(jar.entries())) {
                        if (!entry.isDirectory()) names.add(entry.getName());
                    }
                }
            } catch (IllegalStateException e) {
                throw new IOException("the jar is closed", e);
            }
            names.forEach(sink);
        };
    }

    /**
     * A jar or class folder on disk, only when it is still what was loaded.
     *
     * @param size           the size of the file when it was loaded
     * @param modifiedMillis its modification time then
     * @throws IOException (from {@link #entries}) the file changed since
     */
    static NameSource of(Path path, long size, long modifiedMillis) {
        return sink -> {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (attributes.size() != size || attributes.lastModifiedTime().toMillis() != modifiedMillis) {
                throw new IOException(path.getFileName() + " has changed since it was loaded");
            }
            read(path).forEach(sink);
        };
    }

    /** A jar or class folder on disk as it is now: for class folders, and for jars that cannot have been replaced. */
    static NameSource of(Path path) {
        return sink -> read(path).forEach(sink);
    }

    private static List<String> read(Path path) throws IOException {
        var names = new ArrayList<String>();
        if (Files.isDirectory(path)) {
            try (Stream<Path> files = Files.walk(path)) {
                for (var file : (Iterable<Path>) files::iterator) {
                    if (Files.isRegularFile(file)) names.add(path.relativize(file).toString().replace('\\', '/'));
                }
            }
            return names;
        }
        try (var zip = new ZipFile(path.toFile())) {
            for (var entry : Collections.list(zip.entries())) {
                if (!entry.isDirectory()) names.add(entry.getName());
            }
        }
        return names;
    }
}
