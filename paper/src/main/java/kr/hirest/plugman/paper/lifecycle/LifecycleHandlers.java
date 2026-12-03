package kr.hirest.plugman.paper.lifecycle;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType.RegisteredHandler;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import kr.hirest.plugman.paper.check.PluginLists;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Reads the server's lifecycle event handlers without changing them, and keeps the flag that blocks plugin reloading
 * in step with them (design step 15). Handlers are visited through {@code removeMatching} with a predicate that never
 * removes: the usual {@code forEachHandler} would call into event types that cannot take a null event. Main thread.
 */
public final class LifecycleHandlers {
    /**
     * One registered handler.
     *
     * @param blocksReloading whether the type says this handler stops plugins from being reloaded
     */
    public record Handler(AbstractLifecycleEventType<?, ?, ?> type, RegisteredHandler<?, ?> registered, boolean blocksReloading) {
        public LifecycleEventOwner owner() {
            return registered.owner();
        }
    }

    private final PluginLists lists;

    public LifecycleHandlers(PluginLists lists) {
        this.lists = Objects.requireNonNull(lists, "lists");
    }

    /** Every registered handler of every event type, in registration order per type. */
    public List<Handler> all() {
        var out = new ArrayList<Handler>();
        for (var type : List.copyOf(lists.lifecycleEventTypes())) {
            if (type instanceof AbstractLifecycleEventType<?, ?, ?> known) collect(known, out);
        }
        return out;
    }

    /** The handlers whose owner passes the test; the test sees the owner object itself. */
    public List<Handler> ownedBy(Predicate<? super LifecycleEventOwner> owner) {
        return all().stream().filter(handler -> owner.test(handler.owner())).toList();
    }

    /** True when any registered handler blocks plugin reloading. */
    public boolean anyBlocksReloading() {
        return all().stream().anyMatch(Handler::blocksReloading);
    }

    /**
     * Sets the server's block flag to what the remaining handlers say, and writes only when it differs.
     *
     * @return true when the flag was changed
     */
    public boolean recomputeBlockFlag() {
        var wanted = anyBlocksReloading();
        if (lists.blockPluginReloading() == wanted) return false;
        lists.blockPluginReloading(wanted);
        return true;
    }

    /**
     * Removes every handler whose owner has this plugin name, like the server's own cleanup does, but without needing a
     * plugin object: a plugin whose constructor failed, and a bootstrap context, are found too.
     *
     * @return how many handlers were removed
     */
    public int removeOwnedByName(String name) {
        var removed = new int[1];
        for (var type : List.copyOf(lists.lifecycleEventTypes())) {
            if (type instanceof AbstractLifecycleEventType<?, ?, ?> known) removeByName(known, name, removed);
        }
        return removed[0];
    }

    private static <O extends LifecycleEventOwner, E extends LifecycleEvent> void removeByName(AbstractLifecycleEventType<O, E, ?> type, String name, int[] removed) {
        type.removeMatching(handler -> {
            if (!handler.owner().getPluginMeta().getName().equals(name)) return false;
            removed[0]++;
            return true;
        });
    }

    private static <O extends LifecycleEventOwner, E extends LifecycleEvent> void collect(AbstractLifecycleEventType<O, E, ?> type, List<Handler> out) {
        type.removeMatching(handler -> {
            out.add(new Handler(type, handler, type.blocksReloading(handler.owner())));
            return false;
        });
    }
}
