package bukkit.com.rylinaux.plugman.api;

import java.util.Optional;
import java.util.Set;

/**
 * What the previous instance of a plugin saved, as read by the next one. Every value is a fresh copy.
 *
 * @see PlugManAPI#handedState(org.bukkit.plugin.Plugin)
 */
public interface HandedState {
    /**
     * The version of the instance that saved the values.
     */
    String fromVersion();

    /**
     * true when the old jar is being restored
     */
    boolean afterRollback();

    Set<String> keys();

    /**
     * Empty when the key is unknown, the hand-over is over, or the server cannot rebuild the value.
     */
    Optional<Object> get(String key);

    /**
     * Like {@link #get(String)}, empty when the value is of another type.
     */
    <T> Optional<T> get(String key, Class<T> type);
}
