package kr.hirest.plugman.velocity.probe;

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
        var names = JarNames.read(jar("velocity-plugin.json", "{\"id\":\"x\",\"main\":\"com.old.plugin.Main\"}", "com/old/plugin/Main.class", "com/old/core/Worker.class",
            "com/old/core/Worker$Inner.class", "com/zaxxer/hikari/Pool.class", "META-INF/versions/21/com/old/core/Fast.class", "com/old/plugin/package-info.class",
            "module-info.class", "com/old/plugin/readme.txt")).orElseThrow();
        assertTrue(names.contains("com.old.plugin.Main"));
        assertTrue(names.contains("com.old.core.Worker"));
        assertTrue(names.contains("com.old.core.Worker$Inner"));
        assertTrue(names.contains("com.old.core.Fast"), "a versioned class under its own name");
        assertFalse(names.contains("com.zaxxer.hikari.Pool"), "an unrelocated library is not the plugin");
        assertFalse(names.contains("com.old.plugin.package-info"));
        assertEquals(4, names.size());
        assertTrue(names.all().contains("com.zaxxer.hikari.Pool"), "for the links every class counts");
    }

    @Test
    void withoutADescriptorOrWithAShortPackageEveryClassCounts() throws IOException {
        var names = JarNames.read(jar("velocity-plugin.json", "{\"main\":\"Main\"}", "Main.class", "a/b/C.class")).orElseThrow();
        assertEquals(2, names.size());
        var none = JarNames.read(jar("x", null, "com/x/Y.class")).orElseThrow();
        assertTrue(none.contains("com.x.Y"));
    }

    @Test
    void aJarThatCannotBeReadOrHoldsNoClassGivesNothing() throws IOException {
        assertTrue(JarNames.read(folder.resolve("missing.jar")).isEmpty());
        Files.writeString(folder.resolve("broken.jar"), "not a zip");
        assertTrue(JarNames.read(folder.resolve("broken.jar")).isEmpty());
        assertTrue(JarNames.read(jar("velocity-plugin.json", "{\"main\":\"a.b.C\"}", "readme.txt")).isEmpty());
    }
}
