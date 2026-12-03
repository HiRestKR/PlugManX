package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.PluginId;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipFile;

/**
 * The class names of every plugin, read from its class loader's jars (so also the jars it added to its class path), kept
 * deflated and by plugin id only: nothing here holds a loader, a class or a plugin. It is captured when PlugManX starts
 * and after each load, because the jar on disk may already be a newer one when the plugin is unloaded later. Any thread.
 */
public final class ClassIndex {
    private static final String VERSIONS = "META-INF/versions/";

    private record Entry(byte[] deflated, int count) {
    }

    private final Map<PluginId, Entry> entries = new ConcurrentHashMap<>();

    /**
     * Reads the class names of the jars and folders of {@code loader} and keeps them for {@code id}, replacing older ones.
     *
     * @return the number of class names
     * @throws IOException a jar cannot be read; nothing is kept then
     */
    public int capture(PluginId id, URLClassLoader loader) throws IOException {
        var locations = new ArrayList<Path>();
        for (URL url : loader.getURLs()) {
            if (!"file".equals(url.getProtocol())) continue;
            try {
                locations.add(Path.of(url.toURI()));
            } catch (URISyntaxException | IllegalArgumentException e) {
                throw new IOException("class path entry " + url + " is not a file path", e);
            }
        }
        return capture(id, locations);
    }

    /** Same, from the given jars and folders. */
    public int capture(PluginId id, Collection<Path> locations) throws IOException {
        var names = new LinkedHashSet<String>();
        for (var location : locations) names.addAll(namesIn(location));
        entries.put(id, new Entry(deflate(names), names.size()));
        return names.size();
    }

    /** The class names kept for {@code id}, in binary form ({@code a.b.C$D}); empty when none were captured. */
    public List<String> names(PluginId id) {
        var entry = entries.get(id);
        if (entry == null || entry.count == 0) return List.of();
        return inflate(entry.deflated);
    }

    public boolean has(PluginId id) {
        return entries.containsKey(id);
    }

    /** Forgets the names of {@code id}. */
    public void drop(PluginId id) {
        entries.remove(id);
    }

    /** The class names in a jar or in a folder of class files. {@code META-INF} and {@code module-info} are not classes. */
    public static List<String> namesIn(Path location) throws IOException {
        var names = new LinkedHashSet<String>();
        if (Files.isDirectory(location)) {
            try (Stream<Path> files = Files.walk(location)) {
                for (var file : (Iterable<Path>) files::iterator) {
                    if (Files.isRegularFile(file)) add(names, location.relativize(file).toString().replace('\\', '/'));
                }
            }
        } else {
            try (var zip = new ZipFile(location.toFile())) {
                for (var entry : java.util.Collections.list(zip.entries())) {
                    if (!entry.isDirectory()) add(names, entry.getName());
                }
            }
        }
        return List.copyOf(names);
    }

    /** Adds the class name of a file path inside a class path entry, if it is a class. */
    private static void add(LinkedHashSet<String> names, String path) {
        if (!path.endsWith(".class")) return;
        if (path.startsWith(VERSIONS)) {
            var slash = path.indexOf('/', VERSIONS.length());
            if (slash < 0) return;
            path = path.substring(slash + 1);
        }
        if (path.startsWith("META-INF/") || path.equals("module-info.class")) return;
        names.add(path.substring(0, path.length() - ".class".length()).replace('/', '.'));
    }

    private static byte[] deflate(Collection<String> names) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(bytes, new Deflater(Deflater.BEST_SPEED))) {
            out.write(String.join("\n", names).getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }

    private static List<String> inflate(byte[] deflated) {
        try (var in = new InflaterInputStream(new java.io.ByteArrayInputStream(deflated))) {
            return List.of(new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
