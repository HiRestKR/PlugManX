package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.PluginId;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Uniquely named copies of jars, to load a plugin from (contract A22). They live in {@code jars/loads/<session>}, one
 * folder per run of the JVM, and each copy has a sibling {@code <copy>.origin} (UTF-8, where its jar lay in plugins/).
 * A start removes the folders of other sessions and keeps its own, so a PlugManX that is enabled again inside the same JVM
 * still finds the copies that running plugins use; those count as in use until a plugin is recorded with another jar.
 * Only files directly inside the session folder are ever deleted.
 */
final class LoadCopies {
    /**
     * @param stamp what the jar in plugins/ looked like around the copy; null for a copy of a stored jar, for a jar that
     *              changed while it was copied, and for a copy found at start
     */
    private record Copy(Path origin, JarStamp stamp) {
    }

    private final Path loads;
    private final Path folder;
    private final ReentrantLock files;
    private final JarStamp.Reader reader;
    private final Consumer<IOException> failed;
    private final Map<Path, Copy> copies = new ConcurrentHashMap<>();
    private final Map<PluginId, Path> inUse = new ConcurrentHashMap<>();
    private final Set<Path> adopted = ConcurrentHashMap.newKeySet();
    private final Set<Path> stuck = ConcurrentHashMap.newKeySet();

    LoadCopies(Path loads, String session, ReentrantLock files, JarStamp.Reader reader, Consumer<IOException> failed) {
        this.loads = loads;
        this.folder = loads.resolve(session);
        this.files = files;
        this.reader = reader;
        this.failed = failed;
    }

    /**
     * The name of the folder of this run: the start of the JVM in milliseconds and its process id.
     */
    static String session() {
        return ManagementFactory.getRuntimeMXBean().getStartTime() + "-" + ProcessHandle.current().pid();
    }

    /**
     * Off the main thread.
     *
     * @param origin  where the jar lies in plugins/
     * @param trusted the jar is the file in plugins/ itself, so its stamp around the copy is the stamp of the origin
     */
    Path copy(Path jar, Path origin, boolean trusted) throws IOException {
        files.lock();
        try {
            Files.createDirectories(folder);
            var name = jar.getFileName().toString();
            var stem = name.endsWith(".jar") ? name.substring(0, name.length() - 4) : name;
            var target = folder.resolve(stem + "-" + UUID.randomUUID().toString().substring(0, 8) + ".jar").toAbsolutePath().normalize();
            var before = trusted ? stampOf(jar) : null;
            Files.writeString(sidecar(target), origin.toString(), StandardCharsets.UTF_8);
            try {
                Files.copy(jar, target);
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(sidecar(target));
                throw e;
            }
            var stamp = before != null && before.equals(stampOf(jar)) ? before : null;
            copies.put(target, new Copy(origin, stamp));
            return target;
        } finally {
            files.unlock();
        }
    }

    boolean owns(Path jar) {
        return copies.containsKey(normal(jar));
    }

    /**
     * Where the jar of a copy lay in plugins/. Any thread, no file access.
     */
    Optional<Path> origin(Path jar) {
        return Optional.ofNullable(copies.get(normal(jar))).map(Copy::origin);
    }

    /**
     * What the jar in plugins/ looked like around the copy, or null (not a copy, not trusted, or found at start).
     */
    JarStamp originStamp(Path jar) {
        var copy = copies.get(normal(jar));
        return copy == null ? null : copy.stamp();
    }

    /**
     * The plugin now runs from this jar (a copy, or any other file, which frees the copy it ran from, and a copy found at
     * start whose origin it is). Any thread.
     */
    void use(PluginId id, Path jar) {
        var path = normal(jar);
        if (copies.containsKey(path)) {
            inUse.put(id, path);
            adopted.remove(path);
            return;
        }
        inUse.remove(id);
        adopted.removeIf(copy -> path.equals(copies.get(copy) == null ? null : copies.get(copy).origin()));
    }

    /**
     * The plugin's jar lies at another place in plugins/ now: the copy it runs from remembers that.
     */
    void rebase(PluginId id, Path origin) {
        var copy = inUse.get(id);
        if (copy != null) copies.computeIfPresent(copy, (key, old) -> new Copy(origin, old.stamp()));
    }

    /**
     * Deletes a copy unless a plugin runs from it.
     *
     * @return whether the copy is gone
     */
    boolean delete(Path copy) {
        var path = normal(copy);
        if (!isCopyPath(path) || inUse.containsValue(path) || adopted.contains(path)) return false;
        return remove(path, true);
    }

    /**
     * The instance that ran from this copy is gone and not listed any more: forgets the use and deletes the copy.
     */
    boolean release(Path copy) {
        var path = normal(copy);
        if (!isCopyPath(path)) return false;
        inUse.values().removeIf(path::equals);
        adopted.remove(path);
        return remove(path, true);
    }

    /**
     * Tries again what could not be deleted before, without a line in the log. Off the main thread.
     */
    void retry() {
        for (var path : Set.copyOf(stuck)) {
            if (!inUse.containsValue(path) && !adopted.contains(path)) remove(path, false);
        }
    }

    /**
     * Removes the folders of other sessions, adopts the copies of this one. Best effort: what cannot be deleted (a copy
     * that is still open, a folder somebody put there) stays and is reported, and never stops the store from starting.
     */
    void clear() {
        try {
            Files.createDirectories(loads);
            try (var children = Files.newDirectoryStream(loads)) {
                for (var child : children) {
                    if (!child.equals(folder)) deleteTree(child);
                }
            }
        } catch (IOException e) {
            failed.accept(e);
        } catch (DirectoryIteratorException e) {
            failed.accept(e.getCause());
        }
        adopt();
    }

    /**
     * Reads the copies of the own session folder and their origin files; they count as in use. Deletes origin files that
     * lost their copy.
     */
    void adopt() {
        copies.clear();
        inUse.clear();
        adopted.clear();
        if (!Files.isDirectory(folder)) return;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(folder)) {
            for (var child : children) {
                var name = child.getFileName().toString();
                if (name.endsWith(".jar.origin") && Files.notExists(folder.resolve(name.substring(0, name.length() - 7)))) {
                    Files.deleteIfExists(child);
                } else if (name.endsWith(".jar") && Files.isRegularFile(sidecar(child))) {
                    var path = normal(child);
                    copies.put(path, new Copy(Path.of(Files.readString(sidecar(child), StandardCharsets.UTF_8)), null));
                    adopted.add(path);
                }
            }
        } catch (IOException | RuntimeException e) {
            failed.accept(e instanceof IOException io ? io : new IOException(e));
        }
    }

    private boolean remove(Path path, boolean report) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            if (stuck.add(path) && report) failed.accept(e);
            return false;
        }
        stuck.remove(path);
        copies.remove(path);
        try {
            Files.deleteIfExists(sidecar(path));
        } catch (IOException e) {
            // an origin file without its copy is removed at the next start
        }
        return true;
    }

    private void deleteTree(Path root) {
        try {
            Files.walkFileTree(root, new java.nio.file.SimpleFileVisitor<>() {
                @Override
                public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
                    Files.delete(file);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }

                @Override
                public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir);
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            failed.accept(e);
        }
    }

    private JarStamp stampOf(Path jar) {
        try {
            return reader.read(jar);
        } catch (IOException e) {
            return null;
        }
    }

    private boolean isCopyPath(Path path) {
        return folder.equals(path.getParent()) && path.getFileName().toString().endsWith(".jar");
    }

    private static Path sidecar(Path copy) {
        return copy.resolveSibling(copy.getFileName() + ".origin");
    }

    private static Path normal(Path path) {
        return path.toAbsolutePath().normalize();
    }
}
