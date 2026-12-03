package bukkit.com.rylinaux.plugman.api;

import org.bukkit.plugin.Plugin;

import java.lang.ref.WeakReference;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * What plugins registered, as a live map by plugin identity. A plugin is held weakly, and its entry is removed when it is
 * disabled, because the value usually belongs to the plugin and would keep its class loader alive. Identity, not equals:
 * plugins compare by name, so the next instance never meets the entry of the old one. Any thread; no foreign code runs under
 * the lock. Iterating works on a snapshot, and removing through an iterator removes from the table.
 */
final class PluginTable<V> extends AbstractMap<Plugin, V> {
    private static final class Slot<V> {
        private final WeakReference<Plugin> plugin;
        private V value;

        private Slot(Plugin plugin, V value) {
            this.plugin = new WeakReference<>(plugin);
            this.value = value;
        }
    }

    private final List<Slot<V>> slots = new ArrayList<>();

    /** False when the plugin has an entry already. */
    synchronized boolean add(Plugin plugin, V value) {
        expunge();
        if (find(plugin) >= 0) return false;
        slots.add(new Slot<>(plugin, value));
        return true;
    }

    /** A snapshot that the caller may keep or change. */
    synchronized Map<Plugin, V> copy() {
        var copy = new HashMap<Plugin, V>();
        for (var slot : slots) {
            var plugin = slot.plugin.get();
            if (plugin != null) copy.put(plugin, slot.value);
        }
        return copy;
    }

    /** Drops the entries of every plugin that is not in the collection. */
    synchronized void retain(Collection<? extends Plugin> alive) {
        slots.removeIf(slot -> {
            var plugin = slot.plugin.get();
            return plugin == null || alive.stream().noneMatch(other -> other == plugin);
        });
    }

    @Override
    public synchronized V put(Plugin plugin, V value) {
        expunge();
        var at = find(plugin);
        if (at < 0) {
            slots.add(new Slot<>(plugin, value));
            return null;
        }
        var slot = slots.get(at);
        var old = slot.value;
        slot.value = value;
        return old;
    }

    @Override
    public synchronized V get(Object key) {
        var at = key instanceof Plugin plugin ? find(plugin) : -1;
        return at < 0 ? null : slots.get(at).value;
    }

    @Override
    public synchronized boolean containsKey(Object key) {
        return key instanceof Plugin plugin && find(plugin) >= 0;
    }

    @Override
    public synchronized V remove(Object key) {
        var at = key instanceof Plugin plugin ? find(plugin) : -1;
        return at < 0 ? null : slots.remove(at).value;
    }

    @Override
    public synchronized int size() {
        expunge();
        return slots.size();
    }

    @Override
    public synchronized void clear() {
        slots.clear();
    }

    @Override
    public Set<Entry<Plugin, V>> entrySet() {
        return new AbstractSet<>() {
            @Override
            public Iterator<Entry<Plugin, V>> iterator() {
                return PluginTable.this.iterator();
            }

            @Override
            public int size() {
                return PluginTable.this.size();
            }
        };
    }

    private synchronized Iterator<Entry<Plugin, V>> iterator() {
        var snapshot = new ArrayList<Entry<Plugin, V>>();
        for (var slot : slots) {
            var plugin = slot.plugin.get();
            if (plugin != null) snapshot.add(new SimpleImmutableEntry<>(plugin, slot.value));
        }
        var inner = snapshot.iterator();
        return new Iterator<>() {
            private Entry<Plugin, V> last;

            @Override
            public boolean hasNext() {
                return inner.hasNext();
            }

            @Override
            public Entry<Plugin, V> next() {
                if (!inner.hasNext()) throw new NoSuchElementException();
                return last = inner.next();
            }

            @Override
            public void remove() {
                if (last == null) throw new IllegalStateException();
                PluginTable.this.remove(last.getKey());
                last = null;
            }
        };
    }

    private int find(Plugin plugin) {
        for (var i = 0; i < slots.size(); i++) if (slots.get(i).plugin.get() == plugin) return i;
        return -1;
    }

    private void expunge() {
        slots.removeIf(slot -> slot.plugin.get() == null);
    }
}
