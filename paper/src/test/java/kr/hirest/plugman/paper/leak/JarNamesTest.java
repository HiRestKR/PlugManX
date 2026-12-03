package kr.hirest.plugman.paper.leak;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The class names of a plugin come from its jar file alone, and only the plugin's own packages count. */
class JarNamesTest {
    @TempDir
    Path folder;

    private Path jar(String descriptorFile, String descriptor, String... entries) throws IOException {
        var file = folder.resolve("plugin-" + System.nanoTime() + ".jar");
        try (var out = new JarOutputStream(Files.newOutputStream(file))) {
            if (descriptor != null) {
                out.putNextEntry(new JarEntry(descriptorFile));
                out.write(descriptor.getBytes(StandardCharsets.UTF_8));
            }
            for (var entry : entries) out.putNextEntry(new JarEntry(entry));
        }
        return file;
    }

    @Test
    void onlyTheClassesUnderTheFirstTwoSegmentsOfTheMainClassCount() throws IOException {
        var names = JarNames.read(jar("plugin.yml", "name: X\nmain: 'com.old.plugin.Main'\n", "com/old/plugin/Main.class", "com/old/core/Worker.class",
            "com/old/core/Worker$Inner.class", "com/zaxxer/hikari/Pool.class", "META-INF/versions/21/com/old/core/Fast.class", "com/old/plugin/package-info.class",
            "module-info.class", "com/old/plugin/readme.txt")).orElseThrow();
        assertTrue(names.contains("com.old.plugin.Main"));
        assertTrue(names.contains("com.old.core.Worker"));
        assertTrue(names.contains("com.old.core.Worker$Inner"));
        assertTrue(names.contains("com.old.core.Fast"), "a versioned class under its own name");
        assertFalse(names.contains("com.zaxxer.hikari.Pool"), "an unrelocated library is not the plugin");
        assertFalse(names.contains("com.old.plugin.package-info"));
        assertEquals(4, names.size());
    }

    @Test
    void thePaperDescriptorIsReadToo() throws IOException {
        var names = JarNames.read(jar("paper-plugin.yml", "main: net.demo.app.Boot\n", "net/demo/app/Boot.class", "org/other/Lib.class")).orElseThrow();
        assertTrue(names.contains("net.demo.app.Boot"));
        assertFalse(names.contains("org.other.Lib"));
    }

    @Test
    void withoutADescriptorOrWithAShortPackageEveryClassCounts() throws IOException {
        var names = JarNames.read(jar("plugin.yml", "main: Main\n", "Main.class", "a/b/C.class")).orElseThrow();
        assertEquals(2, names.size());
        var none = JarNames.read(jar("x", null, "com/x/Y.class")).orElseThrow();
        assertTrue(none.contains("com.x.Y"));
    }

    @Test
    void aJarThatCannotBeReadOrHoldsNoClassGivesNothing() throws IOException {
        assertTrue(JarNames.read(folder.resolve("missing.jar")).isEmpty());
        Files.writeString(folder.resolve("broken.jar"), "not a zip");
        assertTrue(JarNames.read(folder.resolve("broken.jar")).isEmpty());
        assertTrue(JarNames.read(jar("plugin.yml", "main: a.b.C\n", "readme.txt")).isEmpty());
    }

    @Test
    void theGroupsThatMovedToTheDeepProbeAreNoLongerInTheCheapOnes() {
        var cheap = CheapGroups.ALL.stream().map(Group::name).toList();
        var deep = CheapGroups.ASYNC.stream().map(Group::name).toList();
        assertEquals(java.util.List.of(HolderText.GROUP_COMMANDS, HolderText.GROUP_WORLDS, HolderText.GROUP_NETTY, HolderText.GROUP_ATTACHMENTS), cheap);
        assertEquals(java.util.List.of(HolderText.GROUP_THREADS, HolderText.GROUP_WORKERS, HolderText.GROUP_ASYNC_TASKS, HolderText.GROUP_LISTENERS,
            HolderText.GROUP_SERVICES, HolderText.GROUP_CHANNELS, HolderText.GROUP_APPENDERS, HolderText.GROUP_JUL, HolderText.GROUP_JMX), deep);
        assertTrue(cheap.stream().noneMatch(deep::contains));
    }
}
