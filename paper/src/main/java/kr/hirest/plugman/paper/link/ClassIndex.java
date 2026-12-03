package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.PluginId;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

/**
 * The class names of every plugin: of its jar and of the library jars of its loaders, as the loader sees them. Kept sorted
 * and deflated (UTF-8, one name per line), by plugin id only, so nothing here holds a loader, a class or a plugin. It is
 * captured off the main thread when PlugManX starts and after every load, from what the loader has open (see
 * {@link NameSource}), and dropped when the plugin is unloaded. Any thread.
 *
 * <p>A capture starts with {@link #begin} and publishes with {@link #capture}. Only the newest capture of a plugin may
 * publish: a {@link #drop} or a newer {@code begin} makes an older, slower capture stale, so it can neither bring back the
 * names of a version that was unloaded nor leave an entry for a plugin that is gone.
 *
 * <p>A source that cannot be read, or is not the file that was loaded, leaves the names of the other sources and flags the
 * entry incomplete, so the missing part is never taken for "this plugin has no such classes". Multi-release entries count
 * as the class they replace or add, as far as this Java version uses them; {@code module-info} and everything else under
 * {@code META-INF/} is no class.
 */
public final class ClassIndex {
    private static final String VERSIONS = "META-INF/versions/";

    private record Entry(byte[] deflated, int count, boolean complete) {
    }

    /** What became of a capture. */
    public enum Outcome {
        /** Published, and every source was read. */
        COMPLETE,
        /** Published with the names that could be read; at least one source could not be. */
        INCOMPLETE,
        /** Not published: the plugin was dropped or a newer capture began. */
        STALE
    }

    /** The right of one capture to publish; get it from {@link #begin}. */
    public static final class Capture {
        private final PluginId id;
        private final CompletableFuture<Void> done = new CompletableFuture<>();

        private Capture(PluginId id) {
            this.id = id;
        }
    }

    /**
     * @param plugins    plugins with an entry
     * @param incomplete entries that could not be read in full
     * @param names      class names over all entries
     * @param bytes      deflated size over all entries
     */
    public record Stats(int plugins, int incomplete, long names, long bytes) {
    }

    private final Map<PluginId, Entry> entries = new ConcurrentHashMap<>();
    private final Map<PluginId, Capture> current = new ConcurrentHashMap<>();

    /**
     * Starts a capture of {@code id}; it replaces a running one, which becomes stale. Call it where the plugin is loaded, so
     * that {@link #pending} is true from then on.
     */
    public Capture begin(PluginId id) {
        var capture = new Capture(id);
        var older = new Capture[1];
        current.compute(id, (key, now) -> {
            older[0] = now;
            entries.remove(key);
            return capture;
        });
        if (older[0] != null) older[0].done.complete(null);
        return capture;
    }

    /**
     * Reads the sources and publishes their class names for the plugin of {@code capture}, unless the capture went stale
     * meanwhile. Blocks on file reads: call it from an async task. Never throws for a source that cannot be read.
     */
    public Outcome capture(Capture capture, List<NameSource> sources) {
        try {
            var names = new TreeSet<String>();
            var complete = true;
            for (var source : sources) {
                try {
                    source.entries(path -> addName(path, names));
                } catch (IOException | RuntimeException e) {
                    complete = false;
                }
            }
            var entry = deflate(names, complete);
            var published = new boolean[1];
            current.compute(capture.id, (key, now) -> {
                if (now == capture) {
                    entries.put(key, entry);
                    published[0] = true;
                }
                return now;
            });
            return !published[0] ? Outcome.STALE : complete ? Outcome.COMPLETE : Outcome.INCOMPLETE;
        } finally {
            capture.done.complete(null);
        }
    }

    /**
     * Ends a capture that will never run, for example because the scheduler refused the task, so that nobody waits for it. The
     * plugin has no names then, which scans report as unknown.
     */
    public void abandon(Capture capture) {
        current.remove(capture.id, capture);
        capture.done.complete(null);
    }

    /** {@link #begin} and {@link #capture} of jars and folders on disk as they are now; true when every one was read. */
    public boolean capture(PluginId id, List<Path> locations) {
        return capture(begin(id), locations.stream().map(NameSource::of).toList()) == Outcome.COMPLETE;
    }

    /**
     * A future that completes when the capture that is running for {@code id} has ended, or at once when none is. It is a
     * copy: completing it, or giving it a timeout, changes nothing for others.
     */
    public CompletableFuture<Void> pending(PluginId id) {
        var capture = current.get(id);
        return capture == null ? CompletableFuture.completedFuture(null) : capture.done.copy();
    }

    /**
     * @return the class names in sorted order, nothing when no capture was published for {@code id}
     */
    public Optional<Iterable<String>> names(PluginId id) {
        var entry = entries.get(id);
        if (entry == null) return Optional.empty();
        Iterable<String> names = () -> inflate(entry).iterator();
        return Optional.of(names);
    }

    /** Whether names were published for {@code id} and every source was read. */
    public boolean complete(PluginId id) {
        var entry = entries.get(id);
        return entry != null && entry.complete;
    }

    /** Forgets {@code id} and makes a running capture of it stale; call it when the plugin is unloaded. */
    public void drop(PluginId id) {
        var dropped = new Capture[1];
        current.compute(id, (key, capture) -> {
            entries.remove(key);
            dropped[0] = capture;
            return null;
        });
        if (dropped[0] != null) dropped[0].done.complete(null);
    }

    public Stats stats() {
        var incomplete = 0;
        var names = 0L;
        var bytes = 0L;
        for (var entry : entries.values()) {
            if (!entry.complete) incomplete++;
            names += entry.count;
            bytes += entry.deflated.length;
        }
        return new Stats(entries.size(), incomplete, names, bytes);
    }

    /**
     * The jars and folders that class loaders search, without duplicates: the file URLs of every {@link URLClassLoader}
     * among them. For tests and for loaders without an open jar; the engine passes what the loader has open instead.
     *
     * @throws IllegalArgumentException a file URL is not a path
     */
    public static List<Path> locations(ClassLoader... loaders) {
        var paths = new LinkedHashSet<Path>();
        for (var loader : loaders) {
            if (!(loader instanceof URLClassLoader urls)) continue;
            for (var url : urls.getURLs()) {
                if (!"file".equals(url.getProtocol())) continue;
                try {
                    paths.add(Path.of(url.toURI()));
                } catch (URISyntaxException e) {
                    throw new IllegalArgumentException("class path entry " + url + " is not a file path", e);
                }
            }
        }
        return List.copyOf(paths);
    }

    private static void addName(String path, Set<String> names) {
        if (!path.endsWith(".class")) return;
        if (path.startsWith(VERSIONS)) {
            var slash = path.indexOf('/', VERSIONS.length());
            if (slash < 0 || !usedByThisJava(path.substring(VERSIONS.length(), slash))) return;
            path = path.substring(slash + 1);
        }
        if (path.startsWith("META-INF/") || path.equals("module-info.class")) return;
        names.add(path.substring(0, path.length() - ".class".length()).replace('/', '.'));
    }

    private static boolean usedByThisJava(String version) {
        try {
            var feature = Integer.parseInt(version);
            return feature >= 9 && feature <= Runtime.version().feature();
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static Entry deflate(Set<String> names, boolean complete) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(bytes, new Deflater(Deflater.BEST_COMPRESSION))) {
            out.write(String.join("\n", names).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new Entry(bytes.toByteArray(), names.size(), complete);
    }

    private static List<String> inflate(Entry entry) {
        if (entry.count == 0) return List.of();
        try (var in = new InflaterInputStream(new ByteArrayInputStream(entry.deflated))) {
            var text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            var names = new ArrayList<String>(entry.count);
            var start = 0;
            for (var at = text.indexOf('\n'); at >= 0; at = text.indexOf('\n', start)) {
                names.add(text.substring(start, at));
                start = at + 1;
            }
            names.add(text.substring(start));
            return names;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
