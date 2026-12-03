package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.link.LoaderLookup;
import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The class loaders of the listed plugins, and the child loaders that were seen: the loader of a listener or command whose
 * parent chain reaches a plugin's loader (an addon that a plugin loads itself). A snapshot of weak references, taken on
 * the main thread; any thread may read it.
 */
final class PluginLoaders implements LoaderLookup {
    private record Entry(WeakReference<ClassLoader> own, List<WeakReference<ClassLoader>> extra) {
    }

    private volatile Map<PluginId, Entry> entries = Map.of();

    /**
     * @param seen objects whose class loaders are looked at: registered listeners, commands
     */
    void refresh(Collection<Plugin> plugins, Iterable<?> seen) {
        var owners = new IdentityHashMap<ClassLoader, PluginId>();
        for (var plugin : plugins) owners.put(plugin.getClass().getClassLoader(), new PluginId(plugin.getName()));
        var checked = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        var children = new HashMap<PluginId, List<WeakReference<ClassLoader>>>();
        for (var object : seen) {
            var loader = object == null ? null : object.getClass().getClassLoader();
            if (loader == null || owners.containsKey(loader) || !checked.add(loader)) continue;
            for (var parent = loader.getParent(); parent != null; parent = parent.getParent()) {
                var owner = owners.get(parent);
                if (owner == null) continue;
                children.computeIfAbsent(owner, key -> new ArrayList<>()).add(new WeakReference<>(loader));
                break;
            }
        }
        var out = new HashMap<PluginId, Entry>();
        owners.forEach((loader, id) -> {
            if (loader != null) out.put(id, new Entry(new WeakReference<>(loader), children.getOrDefault(id, List.of())));
        });
        entries = Map.copyOf(out);
    }

    @Override
    public Optional<ClassLoader> loader(PluginId id) {
        var entry = entries.get(id);
        return entry == null ? Optional.empty() : Optional.ofNullable(entry.own.get());
    }

    @Override
    public Collection<ClassLoader> extra(PluginId id) {
        var entry = entries.get(id);
        return entry == null ? List.of() : alive(entry.extra);
    }

    /** Every plugin loader that is alive. */
    Set<ClassLoader> all() {
        var out = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        for (var entry : entries.values()) out.addAll(alive(List.of(entry.own)));
        return out;
    }

    private static List<ClassLoader> alive(List<WeakReference<ClassLoader>> refs) {
        var out = new ArrayList<ClassLoader>();
        for (var ref : refs) {
            var loader = ref.get();
            if (loader != null) out.add(loader);
        }
        return out;
    }
}
