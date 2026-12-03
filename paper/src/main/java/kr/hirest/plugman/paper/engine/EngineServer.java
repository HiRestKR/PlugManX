package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.Collection;

/** What taking a plugin down and finishing ask of the server. {@link LiveEngineServer} touches it. Main thread. */
interface EngineServer {
    /** The listed plugin with this very name (provided names do not count), or null. */
    Plugin find(PluginId id);

    /** True while the plugin list holds this object. */
    boolean listed(Plugin plugin);

    /** The jar its class loader reads. */
    Path jar(Plugin plugin);

    /** The jars of all listed plugins. */
    Collection<Path> runningJars();

    /** The server's disable; it logs what the plugin throws and swallows it. */
    void disable(Plugin plugin);

    /** Runs {@code onDisable} directly, for a plugin that the server's disable left enabled. */
    void disableDirectly(Plugin plugin);

    /** Recalculates everyone who follows the default permissions. */
    void recalculatePermissions();

    /** Lets the Bukkit scheduler forget the last thing it handled, see {@code ResidualDisable.releaseHead}. */
    void releaseScheduler();

    /** Makes the server catch up with the recipes that were removed, unless something has done so since. */
    void refreshRecipes();
}
