package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The old jars of running plugins, kept so that a failed reload can bring them back: {@code jars/<sha256>.jar} and
 * {@code jars/index.json}.
 *
 * <p>Threads: file work belongs off the main thread and takes the file lock. Reads of the index, {@link #pin},
 * {@link #unpin}, {@link #recordEnabled} (one stat call, the only file access allowed on main: contract rule 7) and
 * {@link #close} never wait for it. Nothing refuses the main thread, because shutdown ends an operation inline.
 *
 * <p>Trust (rule 7): a running jar is captured only when its stamp now and after the copy equals the one recorded at
 * enable; a stored jar is the rollback source only while the plugin runs from the file it was copied from
 * ({@link RunningLinks}). One store writes a folder ({@link StoreLock}); a second one, or one whose index could not be
 * loaded, is read-only: it stores and deletes nothing.
 */
public final class JarStore {
    private static final Duration LOCK_WAIT = Duration.ofSeconds(5);

    /** Nothing more fits, because what takes the space is running or pinned. */
    static final class StoreFullException extends IOException {
        StoreFullException() {
            super("the jar store is full");
        }
    }

    private final Path jars;
    private final Consumer<Reason> console;
    private final StoreIndex index;
    private final StoreView view;
    private final LoadCopies loadCopies;
    private final StorePruner pruner;
    private final StorePlacer placer;
    private final StoreCapture capture;
    private final RunningLinks links;
    private final StoreLock lock;
    private final ReentrantLock files = new ReentrantLock();
    private final ConcurrentHashMap<String, Integer> pins = new ConcurrentHashMap<>();
    private volatile Duration lockWait = LOCK_WAIT;
    private volatile boolean closed;

    /**
     * @param dataDirectory {@code plugins/PlugManX}; the store lives in its {@code jars} folder
     * @param limits        read at every use, so a reloaded config applies at once
     * @param console       gets the {@code store.*} lines
     */
    public JarStore(Path dataDirectory, Messages messages, Supplier<ConfigValues.JarStore> limits, InstantSource clock,
                    Consumer<Reason> console) {
        this(dataDirectory, messages, limits, clock, console, JarStamp::read, () -> {
        });
    }

    JarStore(Path dataDirectory, Messages messages, Supplier<ConfigValues.JarStore> limits, InstantSource clock,
             Consumer<Reason> console, JarStamp.Reader reader, Runnable afterRead) {
        this(dataDirectory, messages, limits, clock, console, reader, afterRead, LoadCopies.session());
    }

    JarStore(Path dataDirectory, Messages messages, Supplier<ConfigValues.JarStore> limits, InstantSource clock,
             Consumer<Reason> console, JarStamp.Reader reader, Runnable afterRead, String session) {
        jars = dataDirectory.resolve("jars").toAbsolutePath().normalize();
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(clock, "clock");
        this.console = Objects.requireNonNull(console, "console");
        var lastSkip = new ConcurrentHashMap<PluginId, MessageKey>();
        index = new StoreIndex(jars, clock, console);
        links = new RunningLinks(jars, reader);
        lock = new StoreLock(jars);
        loadCopies = new LoadCopies(jars.resolve("loads"), session, files, reader, this::failed);
        view = new StoreView(jars, index, lastSkip, loadCopies::origin, links);
        var copier = new JarCopier(reader, afterRead);
        pruner = new StorePruner(index, jars, limits, pins::containsKey, console);
        placer = new StorePlacer(jars, index, view, pruner, copier, reader, files, pins, clock, messages, limits, links);
        capture = new StoreCapture(jars, index, view, placer, copier, loadCopies, links, files, limits, messages, console, lastSkip);
    }

    JarStore lockWait(Duration wait) {
        lockWait = wait;
        return this;
    }

    /**
     * Takes the folder (waits at most 5 s for another store that still closes), reads and repairs the index, removes
     * leftovers of a crash and other sessions' copies, prunes. Off the main thread. When the folder stays taken, one line
     * says so and this store only reads. A store that was closed meanwhile gives the folder back.
     */
    public void start() {
        var owner = lock.acquire(lockWait);
        if (closed) {
            lock.release();
            return;
        }
        files.lock();
        try {
            if (!owner) {
                console.accept(Reason.of(MessageKey.STORE_READ_ONLY, lock.problem()));
                index.read();
                loadCopies.adopt();
                return;
            }
            index.load();
            if (closed) {
                close();
                return;
            }
            if (!index.writable()) {
                loadCopies.adopt();
                return;
            }
            loadCopies.clear();
            pruner.prune(0, Set.of());
        } catch (IOException e) {
            failed(e);
        } finally {
            files.unlock();
        }
    }

    /** For onDisable: nothing is written any more and the folder is free for the next store. Waits only for an index write. */
    public void close() {
        closed = true;
        index.close();
        lock.release();
    }

    /** Takes the stamp of a jar the moment its plugin is enabled (for a copy of a jar in plugins/ the index records the stamp of that jar). */
    public void recordEnabled(PluginId id, Path jar) {
        loadCopies.use(id, jar);
        links.record(id, jar, loadCopies.originStamp(jar));
    }

    /**
     * Keeps the running jar of a plugin, when it is still the jar that was enabled. Never throws: what went wrong is in
     * {@link Capture#skipped()} and once per plugin and reason on the console. A jar already in the store becomes the
     * running one without a copy.
     */
    public Capture captureRunning(PluginInfo info) {
        return capture.capture(info);
    }

    /** The stored copy of the jar the running instance was loaded from; empty when it came from another file. */
    public Optional<StoredJar> running(PluginId id) {
        return view.running(id);
    }

    /** Older jars of the plugin, newest first. */
    public List<StoredJar> history(PluginId id) {
        return view.history(id);
    }

    /** Why a rollback is not possible (the cause only; the planner wraps it), empty when a stored jar of the right size is there. */
    public Optional<Reason> missing(PluginId id) {
        return view.missing(id);
    }

    /** Where the jar of the plugin lies in plugins/ (for a copy or a stored file: where it came from). */
    public Path origin(PluginInfo info) {
        return view.origin(info);
    }

    /** A pinned jar is never deleted. Counts, so that two operations can pin the same jar. */
    public void pin(StoredJar jar) {
        pins.merge(jar.sha256(), 1, Integer::sum);
    }

    public void unpin(StoredJar jar) {
        pins.computeIfPresent(jar.sha256(), (key, count) -> count <= 1 ? null : count - 1);
    }

    public boolean pinned(StoredJar jar) {
        return pins.containsKey(jar.sha256());
    }

    /** Reads the whole stored file: whether it still has its size and its hash. */
    public boolean verify(StoredJar jar) {
        return StorePlacer.intact(jar.path(), jar.sha256(), jar.size());
    }

    /** {@link #verify} and {@link #pin} in one step under the file lock; false (and no pin) when the file is damaged. */
    public boolean verifyAndPin(StoredJar jar) {
        return placer.verifyAndPin(jar);
    }

    /** Deletes what is over the limits (never a running or pinned jar) and retries copies that could not be deleted. */
    public void prune() {
        if (!index.writable()) return;
        loadCopies.retry();
        files.lock();
        try {
            pruner.prune(0, Set.of());
        } catch (IOException e) {
            failed(e);
        } finally {
            files.unlock();
        }
    }

    /**
     * Keeps the bytes of any file as an older jar of the plugin (a prune may delete it at once: see {@link #keepPinned}).
     *
     * @throws IOException not readable, changed while it was read, the store is full or read-only
     */
    public StoredJar keep(PluginId id, Path file) throws IOException {
        return placer.keep(id, file, false);
    }

    /** {@link #keep} and {@link #pin} in one step under the file lock. The caller unpins it. */
    public StoredJar keepPinned(PluginId id, Path file) throws IOException {
        return placer.keep(id, file, true);
    }

    /**
     * Writes a stored jar to {@code target} (stage, then an atomic move over the file that is there). A jar that goes back
     * to the file it was displaced from stays the trusted file of the plugins that run from it.
     *
     * @throws IOException the stored file is damaged or cannot be written; the target is then as it was
     */
    public void restore(StoredJar jar, Path target) throws IOException {
        placer.restore(jar, target);
    }

    /** The first half of {@link #restore}: the checked bytes lie in a part file beside the target, which is not touched. */
    public Path stageRestore(StoredJar jar, Path target) throws IOException {
        return placer.stage(jar, target);
    }

    /** The second half: moves the staged part file over the target. Needs no more space, so it fails only if the move fails. */
    public void commitRestore(StoredJar jar, Path part, Path target) throws IOException {
        placer.commit(jar, part, target);
    }

    /**
     * A uniquely named copy of a jar in plugins/ in the session folder of the store, to load it from (contract A22: a
     * plugin with a bundled datapack gets its own file system this way). Delete it with {@link #deleteLoadCopy}.
     */
    public Path copyForLoad(Path jar) throws IOException {
        return loadCopies.copy(jar, jar.toAbsolutePath().normalize(), true);
    }

    /** A copy of a stored jar; the plugin that runs from it is captured with the origin of the stored jar. */
    public Path copyForLoad(StoredJar jar) throws IOException {
        return loadCopies.copy(jar.path(), jar.origin(), false);
    }

    /**
     * Deletes a copy unless a plugin runs from it (see {@link #recordEnabled}; a copy that an earlier store of this JVM left
     * counts as in use until a plugin is recorded with another jar). Other files are left alone. A deletion that fails (on
     * Windows: still open) is logged once and retried at {@link #prune}.
     *
     * @return whether the copy is gone
     */
    public boolean deleteLoadCopy(Path copy) {
        return loadCopies.delete(copy);
    }

    /** {@link #deleteLoadCopy} for a copy whose instance is gone and not listed any more (not even disabled). */
    public boolean releaseLoadCopy(Path copy) {
        return loadCopies.release(copy);
    }

    /**
     * An update that stayed replaced the jar of the plugin under another name: the plugin's jar lies at {@code origin} in
     * plugins/ now, in the index and for the copy it runs from.
     */
    public void rebase(PluginId id, Path origin) {
        var path = origin.toAbsolutePath().normalize();
        loadCopies.rebase(id, path);
        if (!index.writable()) return;
        try {
            index.update(snapshot -> snapshot.rebased(id, path.toString()));
        } catch (IOException e) {
            failed(e);
        }
    }

    private void failed(IOException e) {
        console.accept(new Reason(MessageKey.STORE_FAILED, List.of(e.toString())));
    }
}
