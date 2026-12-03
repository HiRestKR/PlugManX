package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.store.JarStamp;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.store.StoredJar;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Contract K11, the journal of one bundle: an update file is moved into plugins/ while the bundle is prepared, after the
 * jar that the running instance was loaded from is safe (kept and pinned) in the store. The update keeps its file name;
 * the displaced jar leaves plugins/, as it would at a server start. The displaced jar is the one the instance runs from;
 * when that is gone or the plugin does not run, the jar of that name or the one jar in plugins/ that holds the plugin.
 * A running jar outside plugins/ refuses the update, and so does any other file of that name. Until SAVE everything can
 * be taken back, and only what this journal moved: a file that somebody put in the way meanwhile is never overwritten;
 * the journal then keeps what it has (the pin, the stored copy) and reports the paths. {@code plugins.move} in the data
 * folder ({@link UpdateMarker}) lets the next start settle what a crash interrupted ({@link UpdateRecovery}).
 *
 * <p>Threads: {@code work} guards the list of moves and every file step, so that an undo never runs between two steps of
 * an install. {@link #install} runs off the main thread. {@link #undo} closes the journal from any thread; when the
 * install still runs after the wait, the install itself takes its moves back as soon as it sees the journal closed.
 */
final class UpdateFiles {
    /**
     * @param from       where the update file lay
     * @param to         where it lies now
     * @param origin     the jar in plugins/ that the running instance was loaded from, when there is one
     * @param displaced  the stored copy of that jar, pinned until {@link #release} or a complete {@link #undo}
     * @param placed     what the moved file looked like right after the move; null until it was read
     * @param originGone whether the origin is no longer in plugins/ (replaced by the move, or deleted after it)
     */
    record Move(PluginId id, Path from, Path to, Optional<Path> origin, Optional<StoredJar> displaced, JarStamp placed,
                boolean originGone) {
    }

    /**
     * A file could not be moved; everything moved before was taken back.
     */
    static final class UpdateException extends IOException {
        private final transient Path file;

        UpdateException(Path file, Exception cause) {
            super(cause.toString(), cause);
            this.file = file;
        }

        Path file() {
            return file;
        }
    }

    private final JarStore store;
    private final Path plugins;
    private final Optional<Path> update;
    private final Consumer<Reason> console;
    private final Origins origins;
    private final UpdateMarker marker;
    private final ReentrantLock work = new ReentrantLock();
    private final List<Move> moves = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    UpdateFiles(JarStore store, Path plugins, Optional<Path> update, Path data, Consumer<Reason> console, JarInspector inspector) {
        this.store = store;
        this.plugins = plugins.toAbsolutePath().normalize();
        this.update = update.map(path -> path.toAbsolutePath().normalize());
        this.console = console;
        this.origins = new Origins(this.plugins, inspector);
        this.marker = new UpdateMarker(data);
    }

    /**
     * Moves the update files of the plan in. All or nothing: after an exception every move was taken back.
     *
     * @param loadedFrom for the members that run: the file in plugins/ their instance came from
     */
    void install(Plan plan, Map<PluginId, Path> loadedFrom) throws UpdateException {
        work.lock();
        try {
            for (var id : plan.loadOrder()) {
                var jar = plan.jars().get(id);
                if (jar == null || update.isEmpty() || !jar.toAbsolutePath().normalize().startsWith(update.get())) continue;
                try {
                    if (closed) throw new IOException("the operation ended");
                    installOne(id, jar, loadedFrom.get(id));
                    if (closed) throw new IOException("the operation ended");
                } catch (IOException | RuntimeException e) {
                    undoLocked();
                    throw new UpdateException(jar, e);
                }
            }
        } finally {
            work.unlock();
        }
    }

    private void installOne(PluginId id, Path jar, Path loadedFrom) throws IOException {
        var to = plugins.resolve(jar.getFileName().toString());
        var origin = origins.displaced(id, loadedFrom, to);
        var same = to.equals(origin);
        if (!same && Files.exists(to, LinkOption.NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException(to.toString(), null, "it is not the jar that " + id.name() + " runs from");
        Optional<StoredJar> displaced = origin == null ? Optional.empty() : Optional.of(store.keepPinned(id, origin));
        try {
            marker.add(new UpdateMarker.Entry(id.name(), jar.toString(), to.toString(), origin == null ? null : origin.toString(),
                displaced.map(StoredJar::sha256).orElse(null)));
            if (same) Files.move(jar, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.move(jar, to, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            displaced.ifPresent(store::unpin);
            throw e;
        }
        var move = new Move(id, jar, to, Optional.ofNullable(origin), displaced, null, same);
        moves.add(move);
        move = replace(move, new Move(id, jar, to, move.origin(), displaced, JarStamp.read(to), same));
        if (!same && origin != null) {
            Files.delete(origin);
            replace(move, new Move(id, jar, to, move.origin(), displaced, move.placed(), true));
        }
    }

    private Move replace(Move old, Move next) {
        moves.set(moves.indexOf(old), next);
        return next;
    }

    /**
     * Where the chosen jars lie now: the plan's paths, with the moved files at their new place. Any thread.
     */
    Map<PluginId, Path> current(Map<PluginId, Path> jars) {
        var all = new LinkedHashMap<>(jars);
        moves.forEach(move -> all.put(move.id(), move.to()));
        return all;
    }

    /**
     * Closes the journal and takes back what it moved. Never throws, may be called again; what cannot be taken back goes
     * to the console and stays pinned.
     *
     * @param wait how long to wait for an install that still runs
     * @return false when the install still ran after the wait: it takes its moves back itself
     */
    boolean undo(Duration wait) {
        closed = true;
        var locked = false;
        try {
            locked = work.tryLock(wait.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) return false;
        try {
            undoLocked();
        } finally {
            work.unlock();
        }
        return true;
    }

    /**
     * The update stays: the displaced jars are no longer needed for taking it back, and the jar of the plugin lies where the
     * update went, also for a plugin that was rolled back to the old jar.
     */
    void release() {
        work.lock();
        try {
            moves.forEach(move -> {
                move.displaced().ifPresent(store::unpin);
                store.rebase(move.id(), move.to());
            });
            moves.clear();
            marker.clear();
        } finally {
            work.unlock();
        }
    }

    private void undoLocked() {
        var left = false;
        for (var move : List.copyOf(moves).reversed()) {
            moves.remove(move);
            String kept;
            try {
                kept = takeBack(move);
            } catch (IOException | RuntimeException e) {
                kept = e + where(move);
            }
            if (kept != null) {
                left = true;
                console.accept(Reason.of(MessageKey.STORE_UPDATE_NOT_TAKEN_BACK, move.id().name(), kept));
            }
        }
        if (!left) marker.clear();
    }

    private static String where(Move move) {
        return " (update file: " + move.to() + move.displaced().map(jar -> ", old jar kept in the store: " + jar.path()).orElse("") + ")";
    }

    /**
     * The old jar is staged beside its place first, so that nothing has moved when staging fails, and the last step moves
     * a finished file.
     *
     * @return null when the move is undone; otherwise why everything was left as it is (with the pin kept) and where the files lie
     */
    private String takeBack(Move move) throws IOException {
        if (Files.exists(move.from(), LinkOption.NOFOLLOW_LINKS)) return "a new file lies at " + move.from() + where(move);
        if (move.placed() != null && !sameFile(move.placed(), JarStamp.read(move.to())))
            return move.to() + " is not the file that was moved there" + where(move);
        var restore = move.displaced().isPresent() && move.originGone();
        Path part = null;
        if (restore) {
            var origin = move.origin().orElseThrow();
            if (!store.verify(move.displaced().get())) return "the stored copy of the old jar is damaged" + where(move);
            if (!origin.equals(move.to()) && Files.exists(origin, LinkOption.NOFOLLOW_LINKS)) return "a new file lies at " + origin + where(move);
            part = store.stageRestore(move.displaced().get(), origin);
        }
        try {
            Files.move(move.to(), move.from(), StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            if (part != null) Files.deleteIfExists(part);
            throw e;
        }
        if (restore) {
            try {
                store.commitRestore(move.displaced().get(), part, move.origin().orElseThrow());
            } catch (IOException | RuntimeException e) {
                return e + " (the update lies at " + move.from() + " again; the old jar is not at " + move.origin().orElseThrow()
                    + move.displaced().map(jar -> ", it is kept in the store: " + jar.path()).orElse("") + ")";
            }
        }
        move.displaced().ifPresent(store::unpin);
        return null;
    }

    /**
     * The same file: size, modification time and file key. The change time is left out, because a chmod or a hard link
     * changes it without touching the bytes.
     */
    private static boolean sameFile(JarStamp a, JarStamp b) {
        return a.size() == b.size() && a.modified().equals(b.modified()) && Objects.equals(a.fileKey(), b.fileKey());
    }
}
