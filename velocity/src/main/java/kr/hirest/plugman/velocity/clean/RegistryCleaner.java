package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.Objects;

/**
 * Takes the target out of the proxy's plugin registry. {@link #closeGate} removes only the instance entry, right after the
 * lifecycle events, so nothing can look the instance up any more and register more; {@link #clean} does the whole removal
 * ({@code pluginInstances}, every id in {@code pluginsById}, the {@code plugins} set), which is the step that 3.2.1 left
 * out for the set. Entries are matched by identity of the container or the instance. Iterating the synchronized map is done
 * inside {@code synchronized (map)}. Engine thread; both calls are idempotent.
 */
public final class RegistryCleaner {
    private final PluginHandles plugins;
    private final PluginManager manager;

    public RegistryCleaner(VelocityInternals internals, PluginManager manager) {
        plugins = internals.plugins();
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    /** @return whether the instance entry was there and is removed now */
    public boolean closeGate(CleanTarget target, CleanLog log) {
        var removed = new boolean[1];
        log.guard(MessageKey.CLEAN_PLUGIN_LIST, () -> removed[0] = plugins.pluginInstances(manager).remove(target.instance()) != null);
        return removed[0];
    }

    /** @return whether the plugin was still in the id map or in the set */
    public boolean clean(CleanTarget target, CleanLog log) {
        var listed = new boolean[2];
        closeGate(target, log);
        log.guard(MessageKey.CLEAN_PLUGIN_LIST, () -> {
            var byId = plugins.pluginsById(manager);
            synchronized (byId) {
                listed[0] = byId.values().removeIf(container -> container == target.container());
            }
        });
        log.guard(MessageKey.CLEAN_PLUGIN_LIST, () -> listed[1] = plugins.plugins(manager).removeIf(container -> container == target.container()));
        var any = listed[0] || listed[1];
        log.count(MessageKey.CLEAN_PLUGIN_LIST, any ? 1 : 0);
        return any;
    }

    /** How many of the three registries still refer to the target. */
    public int remaining(CleanTarget target) {
        var count = 0;
        if (plugins.pluginInstances(manager).containsKey(target.instance())) count++;
        var byId = plugins.pluginsById(manager);
        synchronized (byId) {
            for (var container : byId.values()) {
                if (container == target.container()) {
                    count++;
                    break;
                }
            }
        }
        for (var container : plugins.plugins(manager)) {
            if (container == target.container()) {
                count++;
                break;
            }
        }
        return count;
    }
}
