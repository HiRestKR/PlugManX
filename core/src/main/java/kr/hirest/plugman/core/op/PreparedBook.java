package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every prepared jar of one bundle, from the moment it arrives to the moment it is taken for a load or handed back for a
 * discard. Thread-safe, because prepare futures complete on any thread. Once closed, a jar that arrives late is refused,
 * and the caller discards it on the main thread.
 */
final class PreparedBook {
    enum Role { NEW, OLD }

    record Key(Role role, PluginId id) {
    }

    private final Map<Key, PreparedJar> ready = new LinkedHashMap<>();
    private final Set<Key> failed = new HashSet<>();
    private int pending;
    private boolean closed;

    synchronized void expect() {
        pending++;
    }

    /**
     * @param jar null when the prepare failed
     * @return false when the book is closed and the jar must be discarded by the caller
     */
    synchronized boolean arrived(Key key, PreparedJar jar) {
        pending--;
        if (jar == null) {
            failed.add(key);
            return true;
        }
        if (closed) return false;
        ready.put(key, jar);
        return true;
    }

    /**
     * Removes and returns the jars of one role that were never taken, to be discarded on the main thread.
     */
    synchronized List<PreparedJar> drain(Role role) {
        var rest = new ArrayList<PreparedJar>();
        ready.entrySet().removeIf(e -> e.getKey().role() == role && rest.add(e.getValue()));
        return rest;
    }

    synchronized boolean settled() {
        return pending <= 0;
    }

    synchronized boolean failed(Key key) {
        return failed.contains(key);
    }

    synchronized boolean has(Key key) {
        return ready.containsKey(key);
    }

    /**
     * Hands the jar over for a load; from now on it is not the book's to discard.
     */
    synchronized PreparedJar take(Key key) {
        return ready.remove(key);
    }

    /**
     * Marks every jar that has not arrived as failed, so that nothing waits for it. Shutdown only.
     */
    synchronized void giveUpWaiting() {
        pending = 0;
    }

    /**
     * Refuses jars from now on and returns the ones that were never taken, to be discarded on the main thread.
     */
    synchronized List<PreparedJar> close() {
        closed = true;
        var rest = new ArrayList<>(ready.values());
        ready.clear();
        return rest;
    }
}
