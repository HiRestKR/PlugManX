package kr.hirest.plugman.velocity.api;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.ProxyServer;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The state keepers by the class loader of their plugin, which is what makes a plugin itself: the instance and the container
 * mean the same entry, and the next instance, in its own loader, never meets the entry of the old one. The loader is held
 * weakly; the keeper belongs to the plugin and would keep the loader alive, so an entry is removed with its plugin. Any
 * thread; no foreign code runs under the lock.
 */
final class KeeperTable {
    private record Slot(WeakReference<ClassLoader> loader, StateKeeper keeper) {
    }

    private final List<Slot> slots = new ArrayList<>();

    /** False when the object is no plugin or its plugin has an entry already. */
    synchronized boolean add(Object plugin, StateKeeper keeper) {
        var loader = loaderOf(plugin);
        if (loader == null || keeper(loader).isPresent()) return false;
        slots.add(new Slot(new WeakReference<>(loader), keeper));
        return true;
    }

    synchronized Optional<StateKeeper> keeper(ClassLoader loader) {
        slots.removeIf(slot -> slot.loader.get() == null);
        return slots.stream().filter(slot -> slot.loader.get() == loader).map(Slot::keeper).findFirst();
    }

    synchronized int remove(ClassLoader loader) {
        var before = slots.size();
        slots.removeIf(slot -> slot.loader.get() == loader);
        return before - slots.size();
    }

    /** Drops the entries of every plugin whose loader is not in the collection. */
    synchronized void retain(Collection<ClassLoader> alive) {
        slots.removeIf(slot -> {
            var loader = slot.loader.get();
            return loader == null || alive.stream().noneMatch(other -> other == loader);
        });
    }

    synchronized void clear() {
        slots.clear();
    }

    synchronized int size() {
        return slots.size();
    }

    /** Null for an object of the proxy or the JDK, and for a container that has no instance yet. */
    private static ClassLoader loaderOf(Object plugin) {
        var instance = plugin instanceof PluginContainer container ? container.getInstance().orElse(null) : plugin;
        var loader = instance == null ? null : instance.getClass().getClassLoader();
        return loader == ProxyServer.class.getClassLoader() ? null : loader;
    }
}
