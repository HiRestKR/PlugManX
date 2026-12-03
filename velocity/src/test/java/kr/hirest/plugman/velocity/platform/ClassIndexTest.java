package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClassIndexTest {
    private static final PluginId ID = new PluginId("p");

    @TempDir
    Path dir;

    private Path jar(String name, String... classes) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var c : classes) entries.put(TestJars.entry(c), TestJars.empty(c));
        entries.put("a/data.txt", new byte[] {1});
        entries.put("module-info.class", new byte[] {1});
        entries.put("META-INF/versions/21/a/C.class", new byte[] {1});
        entries.put("META-INF/services/x", new byte[] {1});
        return TestJars.jar(dir.resolve(name), entries);
    }

    @Test
    void namesAreBinaryClassNamesWithoutMetaInfAndModuleInfo() throws IOException {
        var jar = jar("a.jar", "a.A", "a.A$B");
        assertEquals(List.of("a.A", "a.A$B", "a.C"), ClassIndex.namesIn(jar));
    }

    @Test
    void capturedNamesComeBackAndAreReplacedAndDropped() throws IOException {
        var index = new ClassIndex();
        assertFalse(index.has(ID));
        assertEquals(List.of(), index.names(ID));
        assertEquals(2, index.capture(ID, List.of(jar("a.jar", "a.A"))));
        assertEquals(List.of("a.A", "a.C"), index.names(ID));
        index.capture(ID, List.of(jar("b.jar", "b.X", "b.Y")));
        assertEquals(List.of("b.X", "b.Y", "a.C"), index.names(ID));
        index.drop(ID);
        assertFalse(index.has(ID));
        assertEquals(List.of(), index.names(ID));
    }

    @Test
    void severalLocationsAreMergedWithoutDuplicates() throws IOException {
        var index = new ClassIndex();
        index.capture(ID, List.of(jar("a.jar", "a.A"), jar("b.jar", "a.A", "b.B")));
        assertEquals(List.of("a.A", "a.C", "b.B"), index.names(ID));
    }

    @Test
    void aFolderOfClassFilesIsIndexedToo() throws IOException {
        var folder = Files.createDirectories(dir.resolve("classes/a"));
        Files.write(folder.resolve("F.class"), TestJars.empty("a.F"));
        Files.writeString(folder.resolve("note.txt"), "x");
        assertEquals(List.of("a.F"), ClassIndex.namesIn(dir.resolve("classes")));
    }

    @Test
    void anUnreadableJarKeepsWhatWasThereBefore() throws IOException {
        var index = new ClassIndex();
        index.capture(ID, List.of(jar("a.jar", "a.A")));
        var broken = Files.write(dir.resolve("broken.jar"), new byte[] {1, 2, 3});
        assertThrows(IOException.class, () -> index.capture(ID, List.of(broken)));
        assertEquals(List.of("a.A", "a.C"), index.names(ID));
    }

    @Test
    void manyNamesStayDeflated() throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < 2000; i++) entries.put("pkg/sub/Class" + i + ".class", new byte[] {1});
        var index = new ClassIndex();
        assertEquals(2000, index.capture(ID, List.of(TestJars.jar(dir.resolve("big.jar"), entries))));
        var names = index.names(ID);
        assertEquals(2000, names.size());
        assertTrue(names.contains("pkg.sub.Class1999"));
    }
}
