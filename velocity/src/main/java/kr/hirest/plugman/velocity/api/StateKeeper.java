package kr.hirest.plugman.velocity.api;

/**
 * Saves the values a plugin wants its next instance to find after a reload or restart.
 *
 * @see PlugManAPI#registerStateKeeper(Object, StateKeeper)
 */
public interface StateKeeper {
    /**
     * Called on the plugin's own executor before anything is unloaded; PlugManX waits at most 5 seconds. Exceptions are logged
     * and ignored.
     *
     * <p>An exception, or taking too long, also drops what this keeper wrote so far, so the next instance sees all of its
     * values or none.
     *
     * @param out takes the values; it writes for the plugin of this keeper and for no other, and only during this call
     */
    void saveState(StateWriter out);
}
