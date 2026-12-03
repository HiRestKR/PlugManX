package bukkit.com.rylinaux.plugman.api;

/**
 * Takes the values of one plugin during {@link StateKeeper#saveState}. Allowed are strings, boxed numbers, UUID, java.time
 * values, enums of the JDK or the server, lists, sets and maps of those, primitive arrays and a few server types such as
 * Location, Vector, NamespacedKey, Color, ItemStack and Component. Classes of plugins are never allowed: a value of such a
 * class would keep the old class loader alive.
 */
public interface StateWriter {
    /**
     * Copies the value at once; later changes of the original do not reach the next instance.
     *
     * @throws IllegalArgumentException type not allowed or limit reached
     */
    void put(String key, Object value);
}
