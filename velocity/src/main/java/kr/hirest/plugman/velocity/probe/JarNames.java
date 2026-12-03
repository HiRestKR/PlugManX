package kr.hirest.plugman.velocity.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * The names of the classes of a plugin, read from the entries of its jar file alone: no class loader is asked, nothing is
 * loaded. Only the classes under the first two package segments of the plugin's main class count, so that a library that
 * the plugin ships without relocating it does not make another plugin's thread look like this one's. Without a readable
 * descriptor every class counts. Reads the whole entry list: for async use, never on the main thread.
 */
final class JarNames {
    private static final int MAX_DESCRIPTOR = 64 * 1024;
    private static final Pattern MAIN = Pattern.compile("\"main\"\\s*:\\s*\"([A-Za-z0-9_.$]+)\"");
    private static final String VERSIONS = "META-INF/versions/";

    private final Set<String> names;
    private final Set<String> all;

    private JarNames(Set<String> names, Set<String> all) {
        this.names = names;
        this.all = all;
    }

    /** Empty when the jar cannot be read or holds no class. */
    static Optional<JarNames> read(Path jar) {
        try (var zip = new ZipFile(jar.toFile())) {
            var all = new HashSet<String>();
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var name = className(entries.nextElement().getName());
                if (name != null) all.add(name);
            }
            if (all.isEmpty()) return Optional.empty();
            var prefix = prefix(descriptorMain(zip));
            var own = new HashSet<>(all);
            if (!prefix.isEmpty()) own.removeIf(name -> !name.startsWith(prefix));
            return own.isEmpty() ? Optional.empty() : Optional.of(new JarNames(Set.copyOf(own), Set.copyOf(all)));
        } catch (IOException | RuntimeException unreadable) {
            return Optional.empty();
        }
    }

    boolean contains(String className) {
        return names.contains(className);
    }

    /** Every class of the jar, also those of libraries that the plugin ships. */
    Set<String> all() {
        return all;
    }

    int size() {
        return names.size();
    }

    private static String className(String entry) {
        if (!entry.endsWith(".class") || entry.equals("module-info.class") || entry.endsWith("/package-info.class")) return null;
        var path = entry;
        if (path.startsWith(VERSIONS)) {
            var slash = path.indexOf('/', VERSIONS.length());
            if (slash < 0) return null;
            path = path.substring(slash + 1);
        }
        if (path.startsWith("META-INF/")) return null;
        return path.substring(0, path.length() - ".class".length()).replace('/', '.');
    }

    private static String descriptorMain(ZipFile zip) throws IOException {
        var entry = zip.getEntry("velocity-plugin.json");
        if (entry == null) return "";
        try (var in = zip.getInputStream(entry)) {
            var matcher = MAIN.matcher(new String(in.readNBytes(MAX_DESCRIPTOR), StandardCharsets.UTF_8));
            return matcher.find() ? matcher.group(1) : "";
        }
    }

    /** {@code com.old.}: the first two segments of the package of the main class, or nothing when it has fewer. */
    private static String prefix(String main) {
        var segments = main.split("\\.");
        if (segments.length < 3) return "";
        return segments[0] + "." + segments[1] + ".";
    }
}
