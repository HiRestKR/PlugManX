package kr.hirest.plugman.paper.leak;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Class and plugin names for holder texts. Names only: no value of any object is ever turned into text, and no method of
 * a plugin class is called to get a name.
 */
final class Names {
    private Names() {
    }

    static String of(Object x) {
        return x == null ? "none" : x.getClass().getName();
    }

    /**
     * The name of a plugin: the name from the ticket for the old plugin itself, the name for a {@code JavaPlugin} (whose
     * {@code getName} is final all the way down) or for a class of the server, and otherwise the class name.
     */
    static String plugin(Plugin plugin, LoaderSet owned) {
        if (plugin == null) return "none";
        if (owned.ownsObject(plugin)) return owned.name();
        if (plugin instanceof JavaPlugin java) return java.getName();
        if (!Trust.server(plugin.getClass())) return of(plugin);
        try {
            var name = plugin.getName();
            return name == null ? of(plugin) : name;
        } catch (RuntimeException e) {
            return of(plugin);
        }
    }
}
