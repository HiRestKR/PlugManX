package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.store.StoredJar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The load copies of one bundle (contract A22). A plugin whose plan has a DATAPACK finding is prepared from a uniquely
 * named copy of its new jar; the old jar of a running paper-plugin is prepared from a copy of the stored file, so that
 * a rollback, too, gets its own zip file system. Fingerprints, stamps and reports never see a copy.
 *
 * <p>Every copy is deleted off the main thread once nothing uses it: when its prepare failed, when its prepared jar was
 * discarded, and when the bundle is over, for every copy the bundle made and every jar a member ran from before, unless
 * a listed plugin runs from it. The store refuses to delete a copy that is in use; a file that cannot be deleted yet
 * (on Windows: still open) is retried by the store when the next operation ends.
 */
final class Copies {
    private final JarStore store;
    private final Tasks tasks;
    private final Set<PluginId> datapack = new HashSet<>();
    private final Map<PluginId, PluginKind> kinds = new ConcurrentHashMap<>();
    private final Set<Path> ranFrom = ConcurrentHashMap.newKeySet();
    private final Set<Path> made = ConcurrentHashMap.newKeySet();
    private final Map<PreparedBook.Key, Path> byKey = new ConcurrentHashMap<>();
    private final Map<PreparedJar, Path> byJar = Collections.synchronizedMap(new IdentityHashMap<>());
    private volatile List<Path> freed = List.of();

    Copies(JarStore store, Tasks tasks, Plan plan) {
        this.store = store;
        this.tasks = tasks;
        for (var finding : plan.findings()) {
            if (finding.feature() == Feature.DATAPACK) datapack.add(finding.plugin());
        }
    }

    /**
     * Main thread, before PREPARE: what a member runs from now.
     */
    void running(PluginInfo info) {
        kinds.put(info.id(), info.kind());
        ranFrom.add(normal(info.jar()));
    }

    /**
     * Off the main thread: the file the engine prepares.
     *
     * @param jar the new jar (role NEW); the stored jar is {@code old} (role OLD)
     * @throws IOException the copy could not be made
     */
    Path source(PreparedBook.Key key, Path jar, StoredJar old) throws IOException {
        Path copy;
        if (key.role() == PreparedBook.Role.NEW) {
            if (!datapack.contains(key.id())) return jar;
            copy = store.copyForLoad(jar);
        } else {
            if (kinds.get(key.id()) != PluginKind.PAPER) return old.path();
            copy = store.copyForLoad(old);
        }
        made.add(normal(copy));
        byKey.put(key, copy);
        return copy;
    }

    /**
     * Any thread: the prepare of this key answered with a jar.
     */
    void arrived(PreparedBook.Key key, PreparedJar jar) {
        var copy = byKey.remove(key);
        if (copy != null) byJar.put(jar, copy);
    }

    /**
     * Any thread: the prepare of this key failed.
     */
    void failed(PreparedBook.Key key) {
        var copy = byKey.remove(key);
        if (copy != null) deleteLater(List.of(copy));
    }

    /**
     * Main thread, after the engine discarded this prepared jar.
     */
    void discarded(PreparedJar jar) {
        var copy = byJar.remove(jar);
        if (copy != null) deleteLater(List.of(copy));
    }

    /**
     * Main thread, when the bundle has ended: whatever no listed plugin runs from is to be deleted by {@link #flush}.
     *
     * @param running the jars of the members that are listed now
     */
    void settle(Collection<Path> running) {
        var inUse = new HashSet<Path>();
        running.forEach(jar -> inUse.add(normal(jar)));
        var all = new HashSet<>(made);
        all.addAll(ranFrom);
        all.removeAll(inUse);
        freed = List.copyOf(all);
    }

    /**
     * Off the main thread, after {@link #settle}.
     */
    void flush() {
        freed.forEach(store::releaseLoadCopy);
    }

    /**
     * Off the main thread, when the bundle ended without touching anything: every copy it made goes, unless in use.
     */
    void flushUntouched() {
        made.forEach(store::deleteLoadCopy);
    }

    private void deleteLater(List<Path> copies) {
        Runnable delete = () -> copies.forEach(store::releaseLoadCopy);
        try {
            tasks.async(delete);
        } catch (Throwable t) {
            delete.run();
        }
    }

    private static Path normal(Path path) {
        return path.toAbsolutePath().normalize();
    }
}
