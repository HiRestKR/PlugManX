package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.PluginLists;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Design step 13: takes the plugin out of the server's plugin list and name table by identity. A name that the target
 * provided goes to the next loaded plugin that provides it, as at start. A failure is fatal: loading the same name would
 * be refused while the old entry is listed. Without a plugin instance nothing was listed. Holds the server's monitor
 * for the plugin list, as the server does. Main thread.
 */
public final class PluginListCleaner implements CleanStep {
    private final Object lock;
    private final List<Plugin> plugins;
    private final Map<String, Plugin> names;

    public PluginListCleaner(PluginLists lists) {
        this(lists.instanceManager(), lists.plugins(), lists.lookupNames());
    }

    PluginListCleaner(Object lock, List<Plugin> plugins, Map<String, Plugin> names) {
        this.lock = Objects.requireNonNull(lock, "lock");
        this.plugins = Objects.requireNonNull(plugins, "plugins");
        this.names = Objects.requireNonNull(names, "names");
    }

    @Override
    public String name() {
        return "plugin-list";
    }

    @Override
    public boolean fatal() {
        return true;
    }

    @Override
    public void run(CleanRun run) {
        var plugin = run.target().plugin();
        if (plugin == null) return;
        var removed = 0;
        synchronized (lock) {
            for (var it = plugins.iterator(); it.hasNext(); ) {
                if (it.next() == plugin) {
                    it.remove();
                    removed++;
                }
            }
            var keys = new ArrayList<String>();
            for (var it = names.entrySet().iterator(); it.hasNext(); ) {
                var entry = it.next();
                if (entry.getValue() != plugin) continue;
                keys.add(entry.getKey());
                it.remove();
            }
            for (var provided : plugin.getPluginMeta().getProvidedPlugins()) keys.add(key(provided));
            for (var key : keys) handOver(key);
        }
        run.count(MessageKey.CLEAN_PLUGIN_LIST, removed);
    }

    private void handOver(String key) {
        if (names.containsKey(key)) return;
        for (var other : plugins) {
            if (!supplies(other, key)) continue;
            names.put(key, other);
            return;
        }
    }

    private static boolean supplies(Plugin plugin, String key) {
        var meta = plugin.getPluginMeta();
        if (key(meta.getName()).equals(key)) return true;
        for (var provided : meta.getProvidedPlugins()) if (key(provided).equals(key)) return true;
        return false;
    }

    private static String key(String name) {
        return name.replace(' ', '_').toLowerCase(Locale.ENGLISH);
    }
}
