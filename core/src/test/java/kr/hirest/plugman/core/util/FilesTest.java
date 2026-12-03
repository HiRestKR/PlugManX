package kr.hirest.plugman.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FilesTest {
    @TempDir
    Path folder;

    @Test
    void writeReplacesTheFileAndLeavesNoTemporaryOne() throws IOException {
        var file = folder.resolve("a").resolve("b.txt");
        Files2.write(file, "one");
        Files2.write(file, "둘");
        assertEquals("둘", Files.readString(file));
        assertFalse(Files.exists(folder.resolve("a").resolve("b.txt.tmp")));
    }
    @Test
    void aFailedWriteLeavesTheFile() throws IOException {
        var file = Files.writeString(folder.resolve("b.txt"), "one");
        Files.createDirectory(folder.resolve("b.txt.tmp"));
        assertThrows(IOException.class, () -> Files2.write(file, "two"));
        assertEquals("one", Files.readString(file));
    }


    @Test
    void aUniqueWriteIgnoresATemporaryNameOfAnEarlierRun() throws IOException {
        var file = Files.writeString(folder.resolve("b.txt"), "one");
        Files.createDirectory(folder.resolve("b.txt.tmp"));
        Files2.writeUnique(file, "two");
        assertEquals("two", Files.readString(file));
        assertEquals(java.util.List.of("b.txt", "b.txt.tmp"), names(), "nothing of ours is left");
    }

    @Test
    void writesThatOverlapNeverCorruptTheFileOrFailEachOther() throws Exception {
        var file = folder.resolve("shared.txt");
        var one = "A".repeat(2_000_000);
        var two = "B".repeat(2_000_001);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (var round = 0; round < 40; round++) {
                var start = new java.util.concurrent.CyclicBarrier(2);
                var first = pool.submit(() -> {
                    start.await();
                    Files2.writeUnique(file, one);
                    return null;
                });
                var second = pool.submit(() -> {
                    start.await();
                    Files2.writeUnique(file, two);
                    return null;
                });
                first.get(60, java.util.concurrent.TimeUnit.SECONDS);
                second.get(60, java.util.concurrent.TimeUnit.SECONDS);
                var text = Files.readString(file);
                assertTrue(text.equals(one) || text.equals(two), "a whole file, not a mix");
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(java.util.List.of("shared.txt"), names());
    }

    private java.util.List<String> names() throws IOException {
        try (var files = Files.list(folder)) {
            return files.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void backupPathsAreFree() throws IOException {
        var first = Files2.backupPath(folder.resolve("backup"), "x", Instant.EPOCH);
        Files.createDirectory(first);
        assertNotEquals(first, Files2.backupPath(folder.resolve("backup"), "x", Instant.EPOCH));
    }

    @Test
    void hashesAreKnown() throws IOException {
        var file = Files.writeString(folder.resolve("abc"), "abc");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashes.sha256(file));
        assertEquals("ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd"
            + "454d4423643ce80e2a9ac94fa54ca49f", Hashes.sha512(file));
    }

    @Test
    void aFailedMoveLeavesNoTemporaryFile() throws IOException {
        var target = Files.createDirectories(folder.resolve("target").resolve("full")).getParent();
        assertThrows(IOException.class, () -> Files2.write(target, "x"));
        assertFalse(Files.exists(folder.resolve("target.tmp")));
    }

    @Test
    void aFailedUniqueWriteLeavesNoTemporaryFileAndTheOldFile() throws IOException {
        var target = Files.createDirectories(folder.resolve("target").resolve("full")).getParent();
        assertThrows(IOException.class, () -> Files2.writeUnique(target, "x"));
        assertTrue(Files.isDirectory(target.resolve("full")));
        assertEquals(java.util.List.of("target"), names());
    }

    @Test
    void uniqueTemporaryNamesMatchThePatternThatTellsThemApart() throws IOException {
        var file = folder.resolve("a.txt");
        Files2.writeUnique(file, "x");
        assertTrue(Files2.UNIQUE_TEMP_SUFFIX.matcher(".k3j9a1-b2c3.tmp").matches());
        assertFalse(Files2.UNIQUE_TEMP_SUFFIX.matcher(".tmp").matches());
        assertEquals(java.util.List.of("a.txt"), names());
    }
}
