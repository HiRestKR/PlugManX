package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.platform.Tasks;

import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Closes the zip file systems that bundled packs of replaced jars leave open in the whole JVM (06 A22). The object is taken
 * when the plugin goes down, because its jar may be deleted long before the data is reloaded, and exactly that object is
 * closed: only after a finished data reload of any cause, some seconds later, and only when neither the resources in use
 * nor any pack the server may open stands on it. Readers on other threads may still hold files of the old resources, hence
 * the delay. A file system that no pack stands on when its plugin goes down is somebody else's and never touched. Main
 * thread; nothing here throws.
 */
final class PackFiles {
    /** What the packs of the server stand on. */
    interface Roots {
        /** Absent when that cannot be seen on this server; then nothing is ever closed. */
        Optional<Set<FileSystem>> inUse();
    }

    /** An open file system and the real path of its jar. */
    record Opened(FileSystem system, Path jar) {
    }

    static final Duration DELAY = Duration.ofSeconds(5);

    private final Tasks tasks;
    private final Roots roots;
    private final Function<Path, Optional<Opened>> open;
    private final BiConsumer<Path, Throwable> failed;
    private final Map<FileSystem, Path> old = new LinkedHashMap<>();

    PackFiles(Tasks tasks, Roots roots, Function<Path, Optional<Opened>> open, BiConsumer<Path, Throwable> failed) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.roots = Objects.requireNonNull(roots, "roots");
        this.open = Objects.requireNonNull(open, "open");
        this.failed = Objects.requireNonNull(failed, "failed");
    }

    /** The open zip file system of a jar, if there is one. Opens nothing. */
    static Optional<Opened> opened(Path jar) {
        try {
            var real = jar.toRealPath();
            var system = FileSystems.getFileSystem(URI.create("jar:" + real.toUri()));
            return system.isOpen() ? Optional.of(new Opened(system, real)) : Optional.empty();
        } catch (FileSystemNotFoundException | IOException none) {
            return Optional.empty();
        }
    }

    /** Takes the file systems of these jars, while their files still exist. They wait for the next finished reload. */
    void remember(Collection<Path> jars) {
        for (var jar : jars) {
            try {
                var opened = open.apply(jar);
                if (opened.isPresent() && standsOn(opened.get().system())) old.putIfAbsent(opened.get().system(), opened.get().jar());
            } catch (RuntimeException | LinkageError e) {
                failed.accept(jar, e);
            }
        }
    }

    private boolean standsOn(FileSystem system) {
        var inUse = roots.inUse();
        return inUse.isPresent() && inUse.get().contains(system);
    }

    /** After a finished reload, whoever caused it; calling it twice for one reload is fine. Never closes anything now. */
    void reloadFinished() {
        if (old.isEmpty()) return;
        var candidates = Set.copyOf(old.keySet());
        tasks.asyncLater(DELAY, () -> tasks.main(() -> closeUnused(candidates)));
    }

    /** How many are waiting for a finished reload. */
    int waiting() {
        return old.size();
    }

    private void closeUnused(Set<FileSystem> candidates) {
        Optional<Set<FileSystem>> inUse;
        try {
            inUse = roots.inUse();
        } catch (RuntimeException | LinkageError e) {
            candidates.stream().map(old::get).filter(Objects::nonNull).findFirst().ifPresent(jar -> failed.accept(jar, e));
            return;
        }
        if (inUse.isEmpty()) return;
        for (var system : candidates) {
            var jar = old.remove(system);
            // Gone from the map: an earlier check took it. Not open: the server or a plugin closed it.
            if (jar == null || !system.isOpen() || inUse.get().contains(system)) continue;
            close(system, jar);
        }
    }

    /**
     * The JDK closes everything and only then looks the jar up by its real path to take the object out of its table. With
     * the jar deleted that look fails, and whoever opens a jar of that name later gets the closed object. So an empty file
     * stands in for the moment.
     */
    private void close(FileSystem system, Path jar) {
        var standIn = standIn(jar);
        try {
            system.close();
        } catch (NoSuchFileException e) {
            if (system.isOpen()) failed.accept(jar, e);
        } catch (IOException | RuntimeException e) {
            failed.accept(jar, e);
        } finally {
            if (standIn) remove(jar);
        }
    }

    private static boolean standIn(Path jar) {
        try {
            Files.createFile(jar);
            return true;
        } catch (IOException | RuntimeException thereOrNoFolder) {
            return false;
        }
    }

    private void remove(Path jar) {
        try {
            if (Files.size(jar) == 0) Files.delete(jar);
        } catch (IOException | RuntimeException e) {
            failed.accept(jar, e);
        }
    }
}
