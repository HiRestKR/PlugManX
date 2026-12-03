package kr.hirest.plugman.paper.engine;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.util.Objects;

/**
 * Says when {@code onEnable} of the plugin being enabled is over and when {@code onDisable} of the one being disabled
 * begins, so that only plugin code is timed as plugin code: the server calls the enable event right after
 * {@code onEnable} and the disable event right before {@code onDisable}. Registered once as a listener; one watch at a
 * time, found by identity of the plugin. Main thread.
 */
public final class EnableMark implements Listener {
    /** A running watch; close it when the server call has returned. */
    interface Watch extends AutoCloseable {
        @Override
        void close();
    }

    private Plugin plugin;
    private Runnable enabled;
    private Runnable disabling;

    /** {@code then} runs once, at the plugin's enable event. */
    Watch onEnabled(Plugin plugin, Runnable then) {
        return watch(plugin, Objects.requireNonNull(then, "then"), null);
    }

    /** {@code then} runs once, when every other listener of the plugin's disable event has run. */
    Watch onDisabling(Plugin plugin, Runnable then) {
        return watch(plugin, null, Objects.requireNonNull(then, "then"));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void enabled(PluginEnableEvent event) {
        enabled(event.getPlugin());
    }

    void enabled(Plugin now) {
        if (now != plugin || enabled == null) return;
        var then = enabled;
        enabled = null;
        then.run();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void disabling(PluginDisableEvent event) {
        disabling(event.getPlugin());
    }

    void disabling(Plugin now) {
        if (now != plugin || disabling == null) return;
        var then = disabling;
        disabling = null;
        then.run();
    }

    private Watch watch(Plugin target, Runnable onEnabled, Runnable onDisabling) {
        if (plugin != null) throw new IllegalStateException(plugin.getName() + " is still being watched");
        plugin = Objects.requireNonNull(target, "target");
        enabled = onEnabled;
        disabling = onDisabling;
        return () -> {
            plugin = null;
            enabled = null;
            disabling = null;
        };
    }
}
