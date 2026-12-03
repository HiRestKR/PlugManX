package kr.hirest.plugman.velocity.api;

/**
 * Takes the values of a {@link StateKeeper}.
 */
public interface StateWriter {
    /**
     * The value is copied at once: JDK values, lists, sets, maps, arrays of primitives, and the proxy's Key and Component.
     *
     * @throws IllegalArgumentException type not allowed or limit reached
     * @throws IllegalStateException    the keeper's time is over
     */
    void put(String key, Object value);
}
