package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.plugin.Plugin;

/**
 * What the command code needs to know about the plugin being unloaded or loaded. The engine's target reference
 * implements it; tests use their own. All methods are main-thread only.
 */
public interface CommandTarget {
    /** The meta object of the plugin; command nodes of the Brigadier API carry exactly this object. */
    PluginMeta meta();

    /** The plugin instance, or null when its constructor never finished. */
    Plugin plugin();

    /** True when the class of {@code o} was defined by one of the plugin's loaders (loader or library loader). */
    boolean classOwned(Object o);

    /** True when {@code p} is the plugin itself or a plugin object defined by its loaders. */
    boolean owns(Plugin p);

    /**
     * True when {@code type} was defined by one of the plugin's loaders. The default knows nothing, so a help topic
     * factory is then removed only when its own object is class-owned; implement it to find factories by their key.
     */
    default boolean classDefined(Class<?> type) {
        return false;
    }
}
