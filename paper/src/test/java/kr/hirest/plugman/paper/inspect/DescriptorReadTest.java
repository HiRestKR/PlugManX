package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** descriptor(): both kinds with every dependency form, broken inputs, class versions. */
class DescriptorReadTest {
    private static final Jars.Cls MAIN = Jars.Cls.of("a.Main");

    private final PaperJarInspector inspector = new PaperJarInspector(running -> List.of(), (registry, key) -> true, Jars.API, line -> { });

    @TempDir
    Path dir;

    private Path jar(String file, Map<String, byte[]> entries) throws IOException {
        return Jars.jar(dir.resolve(file), entries);
    }

    private static Set<PluginId> ids(String... names) {
        return Set.of(java.util.Arrays.stream(names).map(PluginId::new).toArray(PluginId[]::new));
    }

    @Test
    void pluginYmlGivesIdVersionDependenciesProvidesAndMain() throws IOException {
        var entries = Jars.with(Jars.plugin("My", "a.Main", "depend: [Hard, Other]\nsoftdepend: [Soft]\nloadbefore: [After]\nprovides: [Alias]\n"), MAIN);
        var d = inspector.descriptor(jar("p.jar", entries));
        assertEquals(new PluginId("My"), d.id());
        assertEquals("1.0", d.version());
        assertEquals(PluginKind.BUKKIT, d.kind());
        assertEquals(ids("Hard", "Other"), d.required());
        assertEquals(ids("Soft"), d.optional());
        assertEquals(ids("After"), d.loadBefore());
        assertEquals(Set.of("Alias"), d.provides());
        assertEquals("a.Main", d.mainClass());
        assertEquals(Runtime.version().feature() + 44, d.classVersion());
    }

    @Test
    void paperDependenciesComeFromTheServerSectionWithRequiredByDefault() throws IOException {
        var yaml = """
            provides: [Alias]
            dependencies:
              bootstrap:
                Early:
                  load: BEFORE
              server:
                Hard:
                  load: BEFORE
                Soft:
                  load: BEFORE
                  required: false
                Later:
                  load: AFTER
                  required: false
                  join-classpath: false
                Either:
                  load: OMIT
            """;
        var d = inspector.descriptor(jar("p.jar", Jars.with(Jars.paper("Pap", "a.Main", null, yaml), MAIN)));
        assertEquals(PluginKind.PAPER, d.kind());
        assertEquals(ids("Hard", "Either", "Early"), d.required());
        assertEquals(ids("Soft"), d.optional());
        assertEquals(ids("Later"), d.loadBefore());
        assertEquals(Set.of("Alias"), d.provides());
    }

    @Test
    void theLegacyPaperListsAreMigratedByTheServerParser() throws IOException {
        var yaml = "dependencies:\n  - name: Old\n    required: true\n";
        var d = inspector.descriptor(jar("p.jar", Jars.with(Jars.paper("Pap", "a.Main", null, yaml), MAIN)));
        assertEquals(ids("Old"), d.required());
    }

    @Test
    void aPaperDescriptorWinsWhenBothExist() throws IOException {
        var entries = new LinkedHashMap<>(Jars.plugin("Spigot", "a.Main", ""));
        entries.putAll(Jars.paper("Pap", "a.Main", null, ""));
        var d = inspector.descriptor(jar("p.jar", Jars.with(entries, MAIN)));
        assertEquals(new PluginId("Pap"), d.id());
        assertEquals(PluginKind.PAPER, d.kind());
    }

    @Test
    void theClassVersionIsTheHighestOfTheMainClassAndTheClassesItExtends() throws IOException {
        var entries = Jars.with(Jars.plugin("My", "a.Main", ""), Jars.Cls.of("a.Main").version(61).extending("lib.Newer"),
            Jars.Cls.of("lib.Newer").version(66), Jars.Cls.of("lib.Older").version(52), Jars.Cls.of("lib.Unused").version(69));
        assertEquals(66, inspector.descriptor(jar("p.jar", entries)).classVersion());
    }

    @Test
    void aMultiReleaseJarCountsOnlyTheEntriesThatThisJavaVersionUses() throws IOException {
        var entries = Jars.with(Jars.plugin("My", "a.Main", ""), Jars.Cls.of("a.Main").version(61));
        entries.put("META-INF/MANIFEST.MF", Jars.text("Manifest-Version: 1.0\nMulti-Release: true\n\n"));
        entries.put("META-INF/versions/17/a/Main.class", Jars.Cls.of("a.Main").version(61).bytes());
        entries.put("META-INF/versions/99/a/Main.class", Jars.Cls.of("a.Main").version(99).bytes());
        assertEquals(61, inspector.descriptor(jar("p.jar", entries)).classVersion());
        entries.remove("META-INF/MANIFEST.MF");
        assertEquals(61, inspector.descriptor(jar("q.jar", entries)).classVersion());
    }

    @Test
    void aClassOfAnUnsupportedVersionIsWhatClassVersionReports() throws IOException {
        var entries = Jars.with(Jars.plugin("My", "a.Main", ""), Jars.Cls.of("a.Main").version(ClassFileVersions.TOO_NEW));
        entries.put("lib/Unused.class", Jars.Cls.of("lib.Unused").version(ClassFileVersions.TOO_NEW + 5).bytes());
        assertEquals(ClassFileVersions.TOO_NEW, inspector.descriptor(jar("p.jar", entries)).classVersion());
    }

    @Test
    void theJarIsClosedAfterEveryCall() throws IOException {
        var file = jar("p.jar", Jars.with(Jars.plugin("My", "a.Main", ""), MAIN));
        inspector.descriptor(file);
        inspector.inspect(file, kr.hirest.plugman.core.model.Op.LOAD, java.util.Optional.empty());
        Files.delete(file);
        var broken = jar("b.jar", Jars.plugin("My", "a.Main", "depend: Wrong\n"));
        assertThrows(IOException.class, () -> inspector.descriptor(broken));
        Files.delete(broken);
    }

    @Test
    void aDamagedZipIsAZipException() throws IOException {
        var file = dir.resolve("bad.jar");
        Files.writeString(file, "this is not a zip file at all");
        assertThrows(ZipException.class, () -> inspector.descriptor(file));
        assertThrows(ZipException.class, () -> inspector.inspect(file, kr.hirest.plugman.core.model.Op.LOAD, java.util.Optional.empty()));
        assertThrows(IOException.class, () -> inspector.descriptor(dir.resolve("missing.jar")));
    }

    @Test
    void aJarWithoutDescriptorIsNotAPlugin() throws IOException {
        var plain = jar("c.jar", Map.of("a/Main.class", MAIN.bytes()));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(plain)).getMessage().contains("not a plugin"));
        var server = jar("s.jar", Map.of("META-INF/versions.list", Jars.text("x")));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(server)).getMessage().contains("server jar"));
    }

    @Test
    void anIllegalDescriptorIsAnIoExceptionWithTheParsersText() throws IOException {
        var noName = jar("1.jar", Map.of("plugin.yml", Jars.text("version: 1\nmain: a.Main\n")));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(noName)).getMessage().contains("name is not defined"));
        var wrongType = jar("2.jar", Jars.plugin("My", "a.Main", "depend: Plain\n"));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(wrongType)).getMessage().contains("depend is of wrong type"));
        var reserved = jar("3.jar", Jars.plugin("Bukkit", "a.Main", ""));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(reserved)).getMessage().contains("Restricted name"));
        var spaced = jar("4.jar", Map.of("plugin.yml", Jars.text("name: My Plugin\nversion: 1\nmain: a.Main\n")));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(spaced)).getMessage().contains("space character"));
        var broken = jar("5.jar", Map.of("plugin.yml", Jars.text("name: [unclosed\n")));
        assertThrows(IOException.class, () -> inspector.descriptor(broken));
        var paperNoMain = jar("6.jar", Map.of("paper-plugin.yml", Jars.text("name: P\nversion: 1\napi-version: '1.21'\n")));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(paperNoMain)).getMessage().startsWith("paper-plugin.yml of 6.jar"));
        var paperOld = jar("7.jar", Map.of("paper-plugin.yml", Jars.text("name: P\nversion: 1\nmain: a.Main\napi-version: '1.10'\n")));
        assertTrue(assertThrows(IOException.class, () -> inspector.descriptor(paperOld)).getMessage().contains("too old"));
    }

    @Test
    void theSparkPluginTheServerSkipsIsRefusedWithAClearText() throws IOException {
        var spark = jar("spark.jar", Jars.plugin("spark", "me.lucko.spark.bukkit.BukkitSparkPlugin", ""));
        var e = assertThrows(IOException.class, () -> inspector.descriptor(spark));
        assertTrue(e.getMessage().contains("spark") && e.getMessage().contains("bundles"), e.getMessage());
        assertThrows(IOException.class, () -> inspector.inspect(spark, kr.hirest.plugman.core.model.Op.LOAD, java.util.Optional.empty()));
        var other = jar("other.jar", Jars.with(Jars.plugin("spark", "other.Main", ""), Jars.Cls.of("other.Main")));
        assertEquals(new PluginId("spark"), inspector.descriptor(other).id());
    }

    /** Class file versions above anything this JDK can read. */
    private static final class ClassFileVersions {
        static final int TOO_NEW = java.lang.classfile.ClassFile.latestMajorVersion() + 1;
    }
}
