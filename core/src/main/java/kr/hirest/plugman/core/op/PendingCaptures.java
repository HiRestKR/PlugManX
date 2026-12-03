package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The captures that TRACK of a finished bundle still owes, one future per plugin. The slot is released before TRACK
 * (contract rule 4), so the next operation on the same plugin could pick its rollback source before the jar that runs now
 * is in the store: its PREPARE waits here first. Any thread; nothing is called while anything is locked.
 */
final class PendingCaptures {
    private final ConcurrentHashMap<PluginId, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();

    /**
     * Main thread, before the slot is released.
     *
     * @return to be run when the captures are done, successful or not; may be run again
     */
    Runnable expect(Collection<PluginId> ids) {
        var owed = List.copyOf(ids);
        var done = new CompletableFuture<Void>();
        owed.forEach(id -> pending.put(id, done));
        return () -> {
            owed.forEach(id -> pending.remove(id, done));
            done.complete(null);
        };
    }

    /**
     * Completes when no capture of these plugins is owed any more (of those owed at the time of the call).
     */
    CompletableFuture<Void> of(Collection<PluginId> ids) {
        var waits = ids.stream().map(pending::get).filter(future -> future != null).toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(waits);
    }

    /**
     * The plugins whose capture is still owed.
     */
    Set<PluginId> owed(Collection<PluginId> ids) {
        var still = new LinkedHashSet<PluginId>();
        for (var id : ids) {
            var future = pending.get(id);
            if (future != null && !future.isDone()) still.add(id);
        }
        return still;
    }
}
