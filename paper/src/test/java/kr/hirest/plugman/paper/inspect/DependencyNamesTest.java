package kr.hirest.plugman.paper.inspect;

import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.InvalidPluginException;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ConcurrentModificationException;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

import static kr.hirest.plugman.paper.inspect.Jars.Cls;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The one rule for dependency names that the engine and the descriptor of a jar share (review N7), and N6. */
class DependencyNamesTest {
    @TempDir
    Path dir;

    private static PaperPluginMeta paper(String dependencies) throws IOException {
        var yaml = "name: P\nversion: '1'\nmain: a.Main\napi-version: '1.21'\n" + dependencies;
        return PaperPluginMeta.create(new BufferedReader(new StringReader(yaml)));
    }

    private static Set<PluginId> ids(String... names) {
        return java.util.Arrays.stream(names).map(PluginId::new).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void aRequiredEntryIsRequiredWhateverItsLoadOrder() throws IOException {
        var names = DependencyNames.of(paper("""
            dependencies:
              server:
                Before: {load: BEFORE}
                After: {load: AFTER}
                Omit: {load: OMIT}
                Plain: {}
              bootstrap:
                Early: {load: OMIT}
            """));
        assertEquals(ids("Before", "After", "Omit", "Plain", "Early"), names.required());
        assertEquals(ids("After"), names.loadBefore());
        assertEquals(Set.of(), names.optional());
    }

    @Test
    void anOptionalServerEntryIsOptionalOnlyWhenItOrdersOrJoinsItsClasses() throws IOException {
        var names = DependencyNames.of(paper("""
            dependencies:
              server:
                Before: {load: BEFORE, required: false}
                JoinedAfter: {load: AFTER, required: false}
                OrderOnly: {load: AFTER, required: false, join-classpath: false}
                Omit: {load: OMIT, required: false}
                Silent: {required: false}
                OmitNoClasspath: {load: OMIT, required: false, join-classpath: false}
            """));
        assertEquals(ids("Before", "JoinedAfter"), names.optional());
        assertEquals(ids("JoinedAfter", "OrderOnly"), names.loadBefore());
        assertEquals(Set.of(), names.required());
    }

    @Test
    void bootstrapEntriesFollowTheSameRulesExceptThatOptionalOnesAreOptional() throws IOException {
        var names = DependencyNames.of(paper("""
            dependencies:
              bootstrap:
                Hard: {load: BEFORE}
                Soft: {load: BEFORE, required: false}
                SoftOmit: {load: OMIT, required: false}
                OrderOnly: {load: AFTER, required: false, join-classpath: false}
                HardAfter: {load: AFTER}
              server:
                Hard: {load: BEFORE, required: false}
            """));
        assertEquals(ids("Hard", "HardAfter"), names.required());
        assertEquals(ids("Soft", "SoftOmit"), names.optional());
        assertEquals(ids("OrderOnly", "HardAfter"), names.loadBefore());
    }

    @Test
    void blankNamesAreSkippedInEveryList() throws IOException, InvalidDescriptionException {
        var names = DependencyNames.of(paper("dependencies:\n  server:\n    '': {load: BEFORE}\n    X: {load: BEFORE}\n"));
        assertEquals(ids("X"), names.required());
        var yml = new PluginDescriptionFile(new StringReader("name: P\nversion: 1\nmain: a.Main\ndepend: [A]\nsoftdepend: ['', B]\nloadbefore: ['', C]\n"));
        var plain = DependencyNames.of(yml);
        assertEquals(ids("A"), plain.required());
        assertEquals(ids("B"), plain.optional());
        assertEquals(ids("C"), plain.loadBefore());
    }

    @Test
    void theDescriptorOfAJarGivesTheSetsOfTheSameMeta() throws IOException {
        var yaml = "dependencies:\n  server:\n    A: {load: AFTER}\n    B: {required: false, load: BEFORE}\n    C: {load: OMIT, required: false}\n"
            + "  bootstrap:\n    D: {required: false, load: AFTER, join-classpath: false}\n";
        var entries = Jars.with(Jars.paper("P", "a.Main", null, yaml), Cls.of("a.Main"));
        var inspector = new PaperJarInspector(running -> java.util.List.of(), (registry, key) -> true, Jars.API, line -> { });
        var descriptor = inspector.descriptor(Jars.jar(dir.resolve("p.jar"), entries));
        var meta = DependencyNames.of(paper(yaml));
        assertEquals(meta.required(), descriptor.required());
        assertEquals(meta.optional(), descriptor.optional());
        assertEquals(meta.loadBefore(), descriptor.loadBefore());
        assertEquals(ids("D", "A"), meta.loadBefore());
    }

    @Test
    void aConcurrentModificationInTheParseIsAPlainIoExceptionAndAnyOtherRuntimeExceptionBlamesTheJar() throws IOException {
        var jar = Jars.jar(dir.resolve("q.jar"), Jars.with(Jars.paper("P", "a.Main", null, ""), Cls.of("a.Main")));
        try (var file = new JarFile(jar.toFile(), true, ZipFile.OPEN_READ, JarFile.runtimeVersion())) {
            var busy = assertThrows(IOException.class, () -> PluginDescriptors.read(file, "q.jar", Jars.API, reader -> {
                throw new ConcurrentModificationException("table");
            }));
            assertFalse(busy instanceof InvalidPluginException, "not cached as a property of the jar");
            assertTrue(busy.getMessage().contains("could not be read this time"), busy.getMessage());
            var broken = assertThrows(IOException.class, () -> PluginDescriptors.read(file, "q.jar", Jars.API, reader -> {
                throw new IllegalStateException("odd");
            }));
            assertTrue(broken instanceof InvalidPluginException);
        }
    }
}
