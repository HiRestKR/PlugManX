package kr.hirest.plugman.velocity.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClassPreloadTest {
    @TempDir
    Path dir;

    static final class Loaded {
        static {
            INITIALISED.incrementAndGet();
        }
    }

    static final class Broken {
        static {
            if (true) throw new IllegalStateException("no");
        }
    }

    private static final AtomicInteger INITIALISED = new AtomicInteger();

    @Test
    void classesAreInitialisedAndUnusableOnesAreCounted() {
        var name = ClassPreloadTest.class.getName();
        var result = ClassPreload.load(List.of(name + "$Loaded", name + "$Broken", "no.such.Class"), getClass().getClassLoader(), () -> false);
        assertEquals(new ClassPreload.Result(1, 2), result);
        assertEquals(1, INITIALISED.get());
    }

    @Test
    void nothingIsLoadedAfterTheStop() {
        var result = ClassPreload.load(List.of("no.such.Class"), getClass().getClassLoader(), () -> true);
        assertEquals(new ClassPreload.Result(0, 0), result);
    }

    @Test
    void onlyClassesOfTheJarAreNamed() throws IOException {
        var jar = dir.resolve("a.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (var entry : List.of("a/B.class", "a/B$C.class", "messages.yml", "module-info.class", "META-INF/versions/25/a/B.class")) {
                out.putNextEntry(new JarEntry(entry));
                out.closeEntry();
            }
        }
        assertEquals(List.of("a.B", "a.B$C"), ClassPreload.names(jar));
    }
}
