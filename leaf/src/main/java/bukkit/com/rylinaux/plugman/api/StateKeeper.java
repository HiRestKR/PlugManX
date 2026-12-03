package bukkit.com.rylinaux.plugman.api;

/**
 * Saves the values a plugin wants its next instance to find after a reload or restart.
 *
 * @see PlugManAPI#registerStateKeeper(org.bukkit.plugin.Plugin, StateKeeper)
 */
public interface StateKeeper {
    /**
     * Main thread, before anything is disabled. Exceptions are logged and ignored.
     *
     * <p>An exception also drops what this keeper wrote so far, so the next instance sees all of its values or none.
     *
     * @param out takes the values; it writes for the plugin of this keeper and for no other, and only during this call
     */
    void saveState(StateWriter out);
}
