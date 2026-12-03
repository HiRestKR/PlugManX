package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Values that plugins hand over to their next instance, kept in memory for one operation. Main thread; a plugin may
 * keep a {@link Writer} or {@link Reader} past the operation, which then only fails or reads empty. Nothing in here
 * refers to a plugin class, so the old class loader is never pinned.
 *
 * <p>Order of one operation: {@link #open}, {@link #writer} per member (SAVE), {@link #seal}, {@link #reader} while the
 * new instances start and the post event runs, {@link #close} in a finally block.
 */
public interface StateVault {
    /**
     * Takes the values of one plugin before it is disabled.
     */
    interface Writer {
        /**
         * Copies the value at once; later changes of the original do not reach the vault. A rejected call changes
         * nothing and leaves no reference to the value, its class or its class loader.
         *
         * @throws IllegalArgumentException type not allowed, or a limit is reached
         * @throws IllegalStateException    the plugin's values were already handed over, or the operation is closed
         */
        void put(String key, Object value);
    }

    /**
     * Gives one plugin the values its previous instance saved.
     */
    interface Reader {
        String fromVersion();

        /**
         * True when the old jar is being restored.
         */
        boolean afterRollback();

        Set<String> keys();

        /**
         * A fresh copy on every call. Empty when the key is unknown, the operation is closed, or the server cannot
         * rebuild the value.
         */
        Optional<Object> get(String key);

        /**
         * Like {@link #get(String)}, empty when the value is of another type. Primitive types read as their wrappers.
         */
        <T> Optional<T> get(String key, Class<T> type);
    }

    /**
     * Starts the operation.
     *
     * @param members the plugins that are being reloaded, each with the version that runs now; only these can own values
     * @throws IllegalStateException another operation is still open
     */
    void open(String opId, Map<PluginId, String> members);

    /**
     * @throws IllegalArgumentException the plugin is not a member of the open operation
     * @throws IllegalStateException    no operation is open, or it is sealed already
     */
    Writer writer(PluginId id);

    /**
     * Ends the saving: no more puts, and readers appear. Without an open operation it does nothing.
     */
    void seal();

    /**
     * The values of a member, only after {@link #seal}. Empty when the plugin saved nothing.
     */
    Optional<Reader> reader(PluginId id);

    /**
     * Marks that the old jar of this member is loaded again; readers taken afterwards say {@link Reader#afterRollback},
     * and what was read before counts as unread again.
     */
    void rolledBack(PluginId id);

    /**
     * Forgets what a member has saved so far, for a state keeper that threw halfway. Only before {@link #seal}.
     */
    void drop(PluginId id);

    /**
     * Throws everything away. Idempotent, also for an operation that is not open or has another id.
     *
     * @return one {@code state.unread} reason per member whose new instance did not get all values
     */
    List<Reason> close(String opId);

    /**
     * Throws away whatever is open, for shutdown and crash paths that do not know the operation.
     */
    void discard();
}
