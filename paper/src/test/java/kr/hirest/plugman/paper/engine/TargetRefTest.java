package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TargetRefTest {
    @TempDir
    Path folder;

    @Test
    void anObjectIsOwnedWhenItsClassWasDefinedByAnOwnLoader() {
        var own = new IsolatedLoader(Marker.class);
        var other = new IsolatedLoader(Marker.class);
        var ref = new TargetRef(FakePlugins.meta("Target"), null, List.of(own));
        assertTrue(ref.classOwned(own.instance(Marker.class)));
        assertTrue(ref.ownsClass(own.instance(Marker.class).getClass()));
        assertFalse(ref.classOwned(other.instance(Marker.class)), "a class of the same name from another loader");
        assertFalse(ref.classOwned(new Marker()));
        assertFalse(ref.classOwned("text"));
        assertFalse(ref.classOwned(null));
        assertFalse(ref.ownsClass(String.class), "the boot loader is null and never owned");
    }

    @Test
    void theLibraryLoaderCountsToo() {
        var plugin = new IsolatedLoader(Marker.class);
        var library = new IsolatedLoader(Marker.class);
        var ref = new TargetRef(FakePlugins.meta("Target"), null, List.of(plugin, library));
        assertTrue(ref.classOwned(library.instance(Marker.class)));
    }

    @Test
    void aPluginIsOwnedByIdentityNotByName() {
        var instance = FakePlugins.plugin("Target");
        var lookalike = FakePlugins.plugin("Target");
        assertEquals(instance, lookalike, "the fake compares by name, as PluginBase does");
        var ref = new TargetRef(instance.getPluginMeta(), instance, List.of());
        assertTrue(ref.owns(instance));
        assertFalse(ref.owns(lookalike));
        assertFalse(ref.owns(FakePlugins.plugin("Other")));
        assertFalse(ref.owns(null));
        assertSame(instance, ref.plugin());
        assertEquals("Target", ref.name());
    }

    @Test
    void withoutAnInstanceThePluginMetaDecides() {
        var meta = FakePlugins.meta("Target");
        var ref = new TargetRef(meta, null, List.of());
        assertTrue(ref.owns(FakePlugins.plugin(meta)));
        assertFalse(ref.owns(FakePlugins.plugin("Target")), "same name, other meta object");
    }

    @Test
    void jarClassNamesComeFromTheEntriesOfTheLoadersJars() throws IOException {
        var jar = folder.resolve("p.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (var name : List.of("a/B.class", "a/c/D.class", "a/package-info.class", "module-info.class",
                "META-INF/versions/21/a/B.class", "a/readme.txt")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(1);
                zip.closeEntry();
            }
        }
        try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            var ref = new TargetRef(FakePlugins.meta("Target"), null, List.of(loader, new IsolatedLoader()));
            assertEquals(Set.of("a.B", "a.c.D"), ref.jarClassNames());
            assertSame(ref.jarClassNames(), ref.jarClassNames(), "computed once");
        }
    }

    @Test
    void anUnreadableJarIsAnError() throws IOException {
        var broken = folder.resolve("broken.jar");
        Files.writeString(broken, "not a zip");
        try (var loader = new URLClassLoader(new URL[]{broken.toUri().toURL()}, null)) {
            var ref = new TargetRef(FakePlugins.meta("Target"), null, List.of(loader));
            assertThrows(UncheckedIOException.class, ref::jarClassNames);
        }
    }
}
