package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.platform.InvalidPluginException;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Everything the inspector learns from the class files and entry names of one jar. The jar is read the way the running
 * JVM would read it: a multi-release jar shows the entries of this Java version, so nothing newer than Java 25 counts.
 * Nested jars are not opened. Not thread safe; one scan per opened jar.
 *
 * <p>The sizes that a zip header declares are not trusted: every read is bounded by what is left of the limit, so a jar
 * that inflates to more than it says cannot exhaust the heap. A class whose signature does not verify is skipped, as the
 * server loads such a plugin until that class is used.
 *
 * @param classes      facts of every class that could be parsed, by internal name
 * @param classVersion highest major version of all class files, also of those that could not be parsed; 0 without classes
 * @param entries      names of all files
 * @param skipped      class files that could not be read or parsed
 * @param firstSkipped the first of them, with the cause; empty when none
 * @param packMeta     the text of every {@code pack.mcmeta}, by entry name
 */
record JarScan(Map<String, ClassFacts> classes, int classVersion, List<String> entries, int skipped, String firstSkipped,
               Map<String, String> packMeta) {
    static final int MAX_CLASSES = 60_000;
    static final long MAX_CLASS_BYTES = 256L << 20;
    private static final int MAX_SMALL_FILE = 1 << 20;
    private static final int MAGIC = 0xCAFEBABE;

    /**
     * @param classes    the most class files a jar may hold
     * @param classBytes the most bytes of class files, inflated
     */
    record Limits(int classes, long classBytes) {
        static final Limits DEFAULT = new Limits(MAX_CLASSES, MAX_CLASS_BYTES);
    }

    private static boolean isClass(String name) {
        return name.endsWith(".class") && !name.startsWith("META-INF/") && !name.equals("module-info.class");
    }

    private static String internalName(String entry) {
        return entry.substring(0, entry.length() - ".class".length());
    }

    /**
     * @throws IOException the jar is damaged, or holds more classes or class bytes than the limits allow
     */
    static JarScan read(JarFile jar, Limits limits) throws IOException {
        var entries = new ArrayList<String>();
        var classEntries = new ArrayList<JarEntry>();
        var packEntries = new ArrayList<JarEntry>();
        var bytes = 0L;
        try (var stream = jar.versionedStream()) {
            for (var entry : (Iterable<JarEntry>) stream::iterator) {
                if (entry.isDirectory()) continue;
                var name = entry.getName();
                entries.add(name);
                if (name.equals("pack.mcmeta") || name.endsWith("/pack.mcmeta")) packEntries.add(entry);
                if (!isClass(name)) continue;
                if (classEntries.size() >= limits.classes()) throw tooLarge("more than " + limits.classes() + " classes");
                bytes += Math.max(entry.getSize(), 0);
                if (bytes > limits.classBytes()) throw tooLarge("more than " + (limits.classBytes() >> 20) + " MB of class files");
                classEntries.add(entry);
            }
        }
        var own = new HashSet<String>();
        for (var entry : classEntries) own.add(internalName(entry.getName()));
        var classes = new HashMap<String, ClassFacts>();
        var version = 0;
        var skipped = 0;
        var first = "";
        var read = 0L;
        for (var entry : classEntries) {
            byte[] data;
            var budget = limits.classBytes() - read;
            try (var in = jar.getInputStream(entry)) {
                data = in.readNBytes((int) Math.min(budget + 1, Integer.MAX_VALUE - 16));
            } catch (SecurityException e) {
                skipped++;
                if (first.isEmpty()) first = entry.getName() + ": " + e.getMessage();
                continue;
            }
            if (data.length > budget) throw tooLarge("more than " + (limits.classBytes() >> 20) + " MB of class files");
            read += data.length;
            var major = majorVersion(data);
            if (major < 0) {
                skipped++;
                if (first.isEmpty()) first = entry.getName() + " is not a class file";
                continue;
            }
            version = Math.max(version, major);
            if (major > ClassFile.latestMajorVersion()) continue;
            try {
                classes.put(internalName(entry.getName()), ClassScanner.scan(data, own));
            } catch (RuntimeException e) {
                skipped++;
                if (first.isEmpty()) first = entry.getName() + ": " + e;
            }
        }
        return new JarScan(classes, version, entries, skipped, first, packMeta(jar, packEntries));
    }

    private static Map<String, String> packMeta(JarFile jar, List<JarEntry> entries) throws IOException {
        var texts = new LinkedHashMap<String, String>();
        for (var entry : entries) {
            try (var in = jar.getInputStream(entry)) {
                var data = in.readNBytes(MAX_SMALL_FILE + 1);
                if (data.length <= MAX_SMALL_FILE) texts.put(entry.getName(), new String(data, StandardCharsets.UTF_8));
            } catch (SecurityException e) {
                // an entry that does not verify has no overlays
            }
        }
        return texts;
    }

    /**
     * The highest class file version among the given classes and the classes of the jar that they extend or implement.
     * Other classes of the jar are never loaded by the server unless the plugin uses them, so they do not count.
     *
     * @param roots dotted names of the main, bootstrapper and loader classes; null entries are ignored
     */
    static int classVersion(JarFile jar, Collection<String> roots) throws IOException {
        var seen = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        for (var root : roots) {
            if (root != null && seen.add(root.replace('.', '/'))) queue.add(root.replace('.', '/'));
        }
        var version = 0;
        while (!queue.isEmpty()) {
            var name = queue.poll();
            var entry = jar.getJarEntry(name + ".class");
            if (entry == null) continue;
            byte[] data;
            try (var in = jar.getInputStream(entry)) {
                data = in.readNBytes(MAX_SMALL_FILE * 64);
            } catch (SecurityException e) {
                continue;
            }
            var major = majorVersion(data);
            version = Math.max(version, major);
            if (major < 0 || major > ClassFile.latestMajorVersion()) continue;
            try {
                var model = ClassFile.of().parse(data);
                model.superclass().ifPresent(type -> add(type.asInternalName(), seen, queue));
                model.interfaces().forEach(type -> add(type.asInternalName(), seen, queue));
            } catch (RuntimeException e) {
                // a class that cannot be parsed has no supertypes to follow
            }
        }
        return version;
    }

    private static void add(String name, java.util.Set<String> seen, ArrayDeque<String> queue) {
        if (seen.add(name)) queue.add(name);
    }

    private static IOException tooLarge(String what) {
        return new InvalidPluginException("jar is too large to inspect (" + what + ")");
    }

    /** The major version in the header of a class file, or -1 when the bytes are no class file. */
    private static int majorVersion(byte[] head) {
        if (head.length < 8) return -1;
        var magic = (head[0] & 0xFF) << 24 | (head[1] & 0xFF) << 16 | (head[2] & 0xFF) << 8 | (head[3] & 0xFF);
        return magic == MAGIC ? (head[6] & 0xFF) << 8 | (head[7] & 0xFF) : -1;
    }
}
