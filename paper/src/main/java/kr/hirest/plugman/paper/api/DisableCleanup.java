package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;

/**
 * Takes what a plugin registered at the API (gentle unload, state keeper) away when it is disabled. MONITOR, so it runs after
 * every other listener of the event; PlugManX has asked the gentle unload before it disables anything (GATE), so nothing
 * that is still needed is lost. Nothing a disabled plugin gave to the API may stay behind: it would keep its class loader.
 */
public final class DisableCleanup implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void disabled(PluginDisableEvent event) {
        PlugManBridge.pluginDisabled(event.getPlugin());
    }
}
