package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.paper.check.Internals;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.OverlayedPackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real zip file systems, opened as the server opens them. */
class PackFilesTest {
    @TempDir
    Path folder;
    private final ManualTasks tasks = new ManualTasks();
    private final List<String> failed = new ArrayList<>();
    private Optional<Set<FileSystem>> inUse = Optional.of(new HashSet<>());
    private final PackFiles files = new PackFiles(tasks, this::look, PackFiles::opened, (jar, thrown) -> failed.add(jar + " " + thrown));
    private RuntimeException lookThrows;
    private Path jar;
    private FileSystem zip;

    private Optional<Set<FileSystem>> look() {
        if (lookThrows != null) throw lookThrows;
        return inUse;
    }

    @BeforeEach
    void open() throws Exception {
        jar = folder.resolve("old pack.jar");
        zip = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of("create", "true"));
        Files.writeString(zip.getPath("pack.mcmeta"), "{}");
        zip.close();
        zip = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of());
        inUse.orElseThrow().add(zip);
    }

    @AfterEach
    void close() throws Exception {
        if (zip.isOpen()) zip.close();
    }

    /** The pack stood on the jar when its plugin went down; a reload without it has finished since. */
    private void reloadWithoutThePack() {
        inUse.orElseThrow().remove(zip);
        files.reloadFinished();
    }

    @Test
    void closesFiveSecondsAfterAFinishedReloadAndNotBefore() {
        files.remember(List.of(jar));
        assertTrue(zip.isOpen(), "before the reload");
        reloadWithoutThePack();
        assertTrue(zip.isOpen(), "directly after it");
        assertEquals(PackFiles.DELAY, tasks.later.getFirst().delay());
        assertEquals(5, PackFiles.DELAY.toSeconds());
        tasks.later.removeFirst().task().run();
        assertTrue(zip.isOpen(), "only on the main thread");
        tasks.main.poll().run();
        assertFalse(zip.isOpen());
        assertEquals(0, files.waiting());
        assertEquals(List.of(), failed);
        assertTrue(Files.exists(jar), "the jar itself is not touched");
    }

    @Test
    void aPackThatStaysIsForgottenAndStaysOpen() {
        files.remember(List.of(jar));
        files.reloadFinished();
        tasks.round();
        assertTrue(zip.isOpen());
        assertEquals(0, files.waiting(), "a live pack again, the next unload names it");
    }

    @Test
    void nothingIsTakenOrClosedWhenTheUseCannotBeSeen() {
        files.remember(List.of(jar));
        var seen = inUse;
        inUse = Optional.empty();
        files.reloadFinished();
        tasks.round();
        assertTrue(zip.isOpen());
        inUse = seen;
        reloadWithoutThePack();
        tasks.round();
        assertFalse(zip.isOpen(), "kept for a later look");
        inUse = Optional.empty();
        files.remember(List.of(jar));
        assertEquals(0, files.waiting());
    }

    @Test
    void aFileSystemThatNoPackStandsOnIsSomebodyElsesAndNeverTouched() {
        inUse.orElseThrow().clear();
        files.remember(List.of(jar));
        assertEquals(0, files.waiting());
        files.reloadFinished();
        assertTrue(tasks.later.isEmpty());
    }

    @Test
    void withoutAReloadItWaitsForTheNextOneAndOnlyObjectsOfBeforeAreLookedAt() throws Exception {
        files.remember(List.of(jar));
        tasks.round();
        assertTrue(zip.isOpen());
        assertEquals(1, files.waiting());
        reloadWithoutThePack();
        // Taken down after that reload: its pack is still served until the next one.
        var second = folder.resolve("second.jar");
        try (var made = FileSystems.newFileSystem(URI.create("jar:" + second.toUri()), Map.of("create", "true"))) {
            Files.writeString(made.getPath("a"), "a");
        }
        try (var other = FileSystems.newFileSystem(URI.create("jar:" + second.toUri()), Map.of())) {
            inUse.orElseThrow().add(other);
            files.remember(List.of(second));
            inUse.orElseThrow().clear();
            tasks.round();
            assertFalse(zip.isOpen());
            assertTrue(other.isOpen());
            assertEquals(1, files.waiting());
        }
    }

    @Test
    void twoNoticesOfOneReloadCloseOnce() {
        files.remember(List.of(jar, jar));
        assertEquals(1, files.waiting());
        reloadWithoutThePack();
        files.reloadFinished();
        tasks.round();
        assertFalse(zip.isOpen());
        assertEquals(List.of(), failed);
    }

    @Test
    void aJarWithoutAnOpenFileSystemIsIgnoredAndNotOpened() throws Exception {
        files.remember(List.of(folder.resolve("never.jar")));
        assertEquals(0, files.waiting());
        assertEquals(Optional.empty(), PackFiles.opened(folder.resolve("never.jar")));
        Files.writeString(folder.resolve("plain.jar"), "x");
        assertEquals(Optional.empty(), PackFiles.opened(folder.resolve("plain.jar")));
    }

    @Test
    void aDeletedJarIsClosedWithoutAWarningAndItsNameIsFreeAgain() throws Exception {
        var sameName = Files.readAllBytes(jar);
        files.remember(List.of(jar));
        Files.delete(jar);
        reloadWithoutThePack();
        tasks.round();
        assertFalse(zip.isOpen());
        assertEquals(List.of(), failed);
        assertFalse(Files.exists(jar), "the stand-in is gone");
        Files.write(jar, sameName);
        assertThrows(FileSystemNotFoundException.class, () -> FileSystems.getFileSystem(URI.create("jar:" + jar.toUri())), "not the closed object");
        try (var again = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
            assertTrue(Files.exists(again.getPath("pack.mcmeta")));
        }
    }

    @Test
    void theJdkItselfComplainsAboutADeletedJarAndKeepsTheClosedObject() throws Exception {
        Files.delete(jar);
        assertThrows(NoSuchFileException.class, zip::close, "control: what the plain close does");
        assertFalse(zip.isOpen());
        Files.writeString(jar, "another jar of that name");
        assertSame(zip, FileSystems.getFileSystem(URI.create("jar:" + jar.toUri())));
        assertEquals(Optional.empty(), PackFiles.opened(jar), "a closed object is not taken");
    }

    @Test
    void aDeletedFolderGivesNoWarningEither() throws Exception {
        var inner = Files.createDirectory(folder.resolve("copies"));
        var copy = Files.copy(jar, inner.resolve("copy.jar"));
        var system = FileSystems.newFileSystem(URI.create("jar:" + copy.toUri()), Map.of());
        inUse.orElseThrow().add(system);
        files.remember(List.of(copy));
        Files.delete(copy);
        Files.delete(inner);
        inUse.orElseThrow().clear();
        files.reloadFinished();
        tasks.round();
        assertFalse(system.isOpen());
        assertEquals(List.of(), failed);
    }

    @Test
    void aNewFileOfTheSameNameStaysAsItIs() throws Exception {
        files.remember(List.of(jar));
        Files.delete(jar);
        Files.writeString(jar, "new");
        reloadWithoutThePack();
        tasks.round();
        assertFalse(zip.isOpen());
        assertEquals("new", Files.readString(jar));
        assertEquals(List.of(), failed);
    }

    @Test
    void oneThatWasClosedAndOpenedAgainByOthersIsNotTouched() throws Exception {
        files.remember(List.of(jar));
        zip.close();
        try (var reopened = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
            reloadWithoutThePack();
            tasks.round();
            assertTrue(reopened.isOpen());
            assertSame(reopened, FileSystems.getFileSystem(URI.create("jar:" + jar.toUri())));
            assertEquals(0, files.waiting());
            assertEquals(List.of(), failed);
        }
    }

    @Test
    void aLookThatThrowsIsReportedAndNothingIsClosed() {
        files.remember(List.of(jar));
        lookThrows = new IllegalStateException("packs");
        reloadWithoutThePack();
        tasks.round();
        assertTrue(zip.isOpen());
        assertEquals(1, failed.size());
        files.remember(List.of(jar));
        assertEquals(2, failed.size(), "taking one down never throws");
    }

    @Test
    void theRootOfARealPackIsSeenThroughAnOverlay() {
        var location = new PackLocationInfo("Plugin/pack", Component.empty(), PackSource.BUILT_IN, Optional.empty());
        var internals = Internals.resolve().packs();
        var plain = new PathPackResources(location, zip.getPath("/data"));
        assertTrue(internals.complete());
        assertEquals(Optional.of(zip), internals.root(plain).map(Path::getFileSystem));
        assertEquals(Optional.of(zip), internals.root(new OverlayedPackResources(plain, List.of(plain))).map(Path::getFileSystem));
    }
}
