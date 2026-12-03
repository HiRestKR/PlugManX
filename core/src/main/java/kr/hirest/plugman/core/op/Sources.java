package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.store.StoredJar;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The stored old jars that one bundle may roll back to, each verified and pinned. PREPARE fills it off the main thread
 * while the main thread may already end the bundle, so the monitor of this object guards the map and the closed flag;
 * the store is never called while it is held. A jar that arrives after {@link #release} is unpinned at once.
 */
final class Sources {
    private final JarStore store;
    private final Map<PluginId, StoredJar> pinned = new LinkedHashMap<>();
    private boolean closed;

    Sources(JarStore store) {
        this.store = store;
    }

    /**
     * Off the main thread: reads the whole stored file and pins it in one step of the store.
     *
     * @return false when the stored file is damaged
     */
    boolean take(PluginId id, StoredJar stored) {
        if (!store.verifyAndPin(stored)) return false;
        synchronized (this) {
            if (!closed) {
                pinned.put(id, stored);
                return true;
            }
        }
        store.unpin(stored);
        return true;
    }

    synchronized StoredJar get(PluginId id) {
        return pinned.get(id);
    }

    /**
     * Unpins everything and takes no more. Any thread, may be called again.
     */
    void release() {
        List<StoredJar> all;
        synchronized (this) {
            closed = true;
            all = new ArrayList<>(pinned.values());
            pinned.clear();
        }
        all.forEach(store::unpin);
    }
}
