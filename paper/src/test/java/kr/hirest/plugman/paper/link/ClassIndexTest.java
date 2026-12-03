package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.inspect.Jars;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The class names per plugin: sorted, compressed, complete or flagged, and safe to use from many threads. */
class ClassIndexTest {
    private static final PluginId ID = new PluginId("P");
    private final ClassIndex index = new ClassIndex();

    @TempDir
    Path dir;

    private static List<String> list(Iterable<String> names) {
        var all = new ArrayList<String>();
        names.forEach(all::add);
        return all;
    }

    private Path jar(String file, String... classEntries) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var name : classEntries) entries.put(name, new byte[] {1});
        return Jars.jar(dir.resolve(file), entries);
    }

    @Test
    void namesAreSortedBinaryNamesOfTheJarAndItsLibraries() throws IOException {
        var plugin = jar("p.jar", "b/Zed.class", "a/Alpha.class", "a/Alpha$Inner.class", "readme.txt", "a/");
        var library = jar("lib.jar", "lib/Util.class");
        assertTrue(index.capture(ID, List.of(plugin, library)));
        assertEquals(List.of("a.Alpha", "a.Alpha$Inner", "b.Zed", "lib.Util"), list(index.names(ID).orElseThrow()));
        assertTrue(index.complete(ID));
    }

    @Test
    void multiReleaseAndModuleEntriesAreCountedAsTheServerLoaderWould() throws IOException {
        var plugin = jar("p.jar", "a/Base.class", "module-info.class", "META-INF/Other.class", "META-INF/versions/17/a/Base.class",
            "META-INF/versions/17/a/Added.class", "META-INF/versions/17/module-info.class", "META-INF/versions/8/a/Old.class",
            "META-INF/versions/" + (Runtime.version().feature() + 1) + "/a/Future.class", "META-INF/versions/x/a/Odd.class",
            "META-INF/versions/17");
        index.capture(ID, List.of(plugin));
        assertEquals(List.of("a.Added", "a.Base"), list(index.names(ID).orElseThrow()));
    }

    @Test
    void anUnreadableJarKeepsTheOtherNamesAndFlagsTheEntryIncomplete() throws IOException {
        var good = jar("good.jar", "a/A.class");
        var bad = dir.resolve("bad.jar");
        Files.writeString(bad, "not a zip");
        assertFalse(index.capture(ID, List.of(good, bad)));
        assertEquals(List.of("a.A"), list(index.names(ID).orElseThrow()), "the names that could be read are kept");
        assertFalse(index.complete(ID));
        assertEquals(1, index.stats().incomplete());
        assertFalse(index.capture(ID, List.of(dir.resolve("missing.jar"))));
        assertEquals(List.of(), list(index.names(ID).orElseThrow()));
        assertTrue(index.capture(ID, List.of(good)));
        assertTrue(index.complete(ID));
        assertEquals(0, index.stats().incomplete());
    }

    @Test
    void aFolderOfClassFilesCountsAndUnknownPluginsHaveNoEntry() throws IOException {
        Files.createDirectories(dir.resolve("classes/x/y"));
        Files.write(dir.resolve("classes/x/y/Z.class"), new byte[] {1});
        Files.write(dir.resolve("classes/notes.txt"), new byte[] {1});
        index.capture(ID, List.of(dir.resolve("classes")));
        assertEquals(List.of("x.y.Z"), list(index.names(ID).orElseThrow()));
        assertTrue(index.names(new PluginId("other")).isEmpty());
        assertFalse(index.complete(new PluginId("other")));
    }

    @Test
    void dropForgetsThePluginAndPluginIdsIgnoreCase() throws IOException {
        index.capture(ID, List.of(jar("p.jar", "a/A.class")));
        assertTrue(index.names(new PluginId("p")).isPresent(), "plugin ids ignore case");
        index.drop(ID);
        assertTrue(index.names(ID).isEmpty());
        assertEquals(new ClassIndex.Stats(0, 0, 0, 0), index.stats());
    }

    @Test
    void theNamesAreKeptCompressed() throws IOException {
        var entries = new String[5000];
        for (var i = 0; i < entries.length; i++) entries[i] = "com/example/plugin/feature" + (i % 50) + "/Handler" + i + ".class";
        index.capture(ID, List.of(jar("big.jar", entries)));
        var stats = index.stats();
        assertEquals(5000, stats.names());
        var raw = list(index.names(ID).orElseThrow()).stream().mapToLong(String::length).sum();
        assertTrue(stats.bytes() * 3 < raw, stats.bytes() + " bytes for " + raw + " characters");
        var all = list(index.names(ID).orElseThrow());
        assertEquals(all.stream().sorted().toList(), all);
        assertEquals(5000, list(index.names(ID).orElseThrow()).size(), "the view can be read again");
    }

    @Test
    void manyThreadsCanCaptureReadAndDropAtOnce() throws Exception {
        var jars = new ArrayList<Path>();
        for (var i = 0; i < 8; i++) jars.add(jar("t" + i + ".jar", "a/C" + i + ".class", "a/D" + i + ".class"));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            var futures = new ArrayList<Future<?>>();
            for (var i = 0; i < 8; i++) {
                var id = new PluginId("p" + i);
                var path = jars.get(i);
                futures.add(pool.submit(() -> {
                    for (var round = 0; round < 50; round++) {
                        index.capture(id, List.of(path));
                        assertEquals(2, list(index.names(id).orElseThrow()).size());
                        if (round % 10 == 9) index.drop(id);
                    }
                }));
            }
            for (var future : futures) future.get();
        } finally {
            pool.shutdownNow();
        }
        assertEquals(0, index.stats().plugins(), "the last round of each thread dropped its plugin");
    }

    @Test
    void locationsAreTheFileUrlsOfTheLoadersWithoutDuplicates() throws IOException {
        var a = jar("a.jar", "a/A.class");
        var b = jar("b.jar", "b/B.class");
        try (var one = new URLClassLoader(new URL[] {a.toUri().toURL(), b.toUri().toURL()}, null);
             var two = new URLClassLoader(new URL[] {b.toUri().toURL(), URI_HTTP}, null)) {
            assertEquals(List.of(a, b), ClassIndex.locations(one, two, ClassLoader.getPlatformClassLoader(), null));
        }
    }

    private static final URL URI_HTTP = httpUrl();

    private static URL httpUrl() {
        try {
            return java.net.URI.create("http://localhost/x.jar").toURL();
        } catch (java.net.MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }
}
