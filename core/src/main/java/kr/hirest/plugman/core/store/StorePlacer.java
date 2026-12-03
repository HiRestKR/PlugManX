package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.util.Hashes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.InstantSource;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Puts checked copies into the store and takes stored jars back out: the file work of {@link JarStore} that changes the
 * index. Every method takes the file lock, and a pin that a caller asks for is taken before the lock is given back, so
 * that no prune can run in between. Off the main thread.
 */
final class StorePlacer {
    private final Path jars;
    private final StoreIndex index;
    private final StoreView view;
    private final StorePruner pruner;
    private final JarCopier copier;
    private final JarStamp.Reader reader;
    private final ReentrantLock files;
    private final Map<String, Integer> pins;
    private final InstantSource clock;
    private final Messages messages;
    private final Supplier<ConfigValues.JarStore> limits;
    private final RunningLinks links;

    StorePlacer(Path jars, StoreIndex index, StoreView view, StorePruner pruner, JarCopier copier, JarStamp.Reader reader,
                ReentrantLock files, Map<String, Integer> pins, InstantSource clock, Messages messages,
                Supplier<ConfigValues.JarStore> limits, RunningLinks links) {
        this.jars = jars;
        this.index = index;
        this.view = view;
        this.pruner = pruner;
        this.copier = copier;
        this.reader = reader;
        this.files = files;
        this.pins = pins;
        this.clock = clock;
        this.messages = messages;
        this.limits = limits;
        this.links = links;
    }

    Path part() {
        return jars.resolve("capture-" + UUID.randomUUID() + ".part");
    }

    /**
     * Copies a file that is not trusted as a running jar into the store, as an older jar of the plugin.
     *
     * @param pin pins the stored jar before the file lock is given back
     */
    StoredJar keep(PluginId id, Path file, boolean pin) throws IOException {
        if (!index.writable()) throw new IOException("the jar store is read-only");
        files.lock();
        try {
            var path = file.toAbsolutePath().normalize();
            var stamp = reader.read(path);
            if (stamp.size() > Math.max(0, limits.get().maxFileMb()) * StoreIndex.MB)
                throw new IOException(messages.plain(MessageKey.REASON_TOO_LARGE));
            var stored = place(id, copier.copy(path, Optional.of(stamp), part()), "", null, false, null);
            links.displaced(path, stamp, stored.sha256());
            if (pin) pins.merge(stored.sha256(), 1, Integer::sum);
            return stored;
        } finally {
            files.unlock();
        }
    }

    /**
     * Writes a stored jar over {@code target}: {@link #stage}, then {@link #commit}.
     */
    void restore(StoredJar jar, Path target) throws IOException {
        commit(jar, stage(jar, target), target);
    }

    /**
     * Copies and checks a stored jar into a part file beside the target; the target is not touched.
     */
    Path stage(StoredJar jar, Path target) throws IOException {
        files.lock();
        try {
            var path = target.toAbsolutePath().normalize();
            var part = path.resolveSibling(path.getFileName() + ".plugman-part");
            var copied = copier.copy(jar.path(), Optional.empty(), part);
            if (!copied.sha256().equals(jar.sha256())) {
                Files.deleteIfExists(part);
                throw new IOException(messages.plain(MessageKey.REASON_STORED_DAMAGED));
            }
            return part;
        } finally {
            files.unlock();
        }
    }

    /**
     * Moves the staged part file over the target. When the target is the file this content was displaced from, the
     * plugins that were loaded from it keep their stamp, in memory and in the index: the bytes are the same, only the
     * file is new.
     */
    void commit(StoredJar jar, Path part, Path target) throws IOException {
        files.lock();
        try {
            var path = target.toAbsolutePath().normalize();
            Files.move(part, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            var renewal = links.restored(path, jar.sha256(), reader.read(path));
            if (renewal == null || !index.writable()) return;
            for (var id : renewal.ids()) index.update(s -> s.restamped(id, renewal.was(), renewal.now()));
        } finally {
            files.unlock();
        }
    }

    /**
     * Reads the whole stored file and pins it when it is intact, under the file lock.
     */
    boolean verifyAndPin(StoredJar jar) {
        files.lock();
        try {
            if (!intact(jar.path(), jar.sha256(), jar.size())) return false;
            pins.merge(jar.sha256(), 1, Integer::sum);
            return true;
        } finally {
            files.unlock();
        }
    }

    static boolean intact(Path file, String sha256, long size) {
        try {
            return Files.size(file) == size && Hashes.sha256(file).equals(sha256);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Moves a finished copy into place and records it. The caller holds the file lock. A file of the same name that is
     * already there is read and, when it is damaged, replaced: content is never trusted by its name.
     *
     * @param stamp for a running jar: what the file it was copied from looked like at enable
     *
     * @throws JarStore.StoreFullException nothing more fits, because what takes the space is running or pinned
     */
    StoredJar place(PluginId id, JarCopier.Copied copied, String version, String origin, boolean running, String stamp)
        throws IOException {
        var sha = copied.sha256();
        var target = jars.resolve(sha + ".jar");
        var added = !index.snapshot().jars().containsKey(sha) || Files.notExists(target);
        pins.merge(sha, 1, Integer::sum);
        try {
            if (added || !intact(target, sha, copied.size()))
                Files.move(copied.part(), target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.deleteIfExists(copied.part());
            index.update(s -> s.withJar(sha, new StoreIndex.Meta(version, copied.size(), clock.instant())));
            var old = index.snapshot().plugins().get(StoreIndex.key(id));
            Set<String> replaced = running && old != null && old.running() != null ? Set.of(old.running()) : Set.of();
            if (!pruner.prune(0, replaced)) {
                if (added) {
                    index.update(s -> s.without(Set.of(sha)));
                    Files.deleteIfExists(target);
                }
                throw new JarStore.StoreFullException();
            }
            index.update(s -> running ? s.running(id, sha, origin, stamp) : s.kept(id, sha));
        } finally {
            pins.computeIfPresent(sha, (key, count) -> count <= 1 ? null : count - 1);
        }
        return view.stored(id, sha);
    }
}
