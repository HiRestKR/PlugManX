package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Answers whether code of an unloaded instance still runs: its executor has work left, or a thread is inside a class that
 * only it has. Holds the retired executor and class names, from the unload until the plugin is quiet or the operation
 * is over. The proxy has no ticks and core asks again at once, so a "no" takes 50 ms. Engine thread.
 */
final class QuietWatch {
    private record Old(ExecutorService pool, CompletableFuture<Set<String>> names) {
    }

    private static final long PACE_MILLIS = 50;

    private final Map<PluginId, Old> watched = new HashMap<>();

    /** @param pool the executor the plugin had, or null */
    void watch(PluginId id, ExecutorService pool, CompletableFuture<Set<String>> names) {
        watched.put(id, new Old(pool, names));
    }

    boolean quiet(PluginId id) {
        var old = watched.get(id);
        if (old == null) return true;
        if (old.pool() != null && !ended(old.pool())) return false;
        if (ThreadSample.inside(old.names().getNow(Set.of()))) {
            pause();
            return false;
        }
        watched.remove(id);
        return true;
    }

    private static boolean ended(ExecutorService pool) {
        try {
            return pool.awaitTermination(PACE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return pool.isTerminated();
        }
    }

    private static void pause() {
        try {
            Thread.sleep(PACE_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The operation is over. */
    void clear() {
        watched.clear();
    }
}
