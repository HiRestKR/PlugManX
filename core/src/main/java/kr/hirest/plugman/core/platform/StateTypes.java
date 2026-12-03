package kr.hirest.plugman.core.platform;

import java.util.Optional;

/**
 * Server types that plugins may hand over. Main thread.
 */
public interface StateTypes {
    boolean isServerClass(Class<?> c);

    /**
     * Empty when the object is not of an allowed server type.
     */
    Optional<Encoded> encode(Object o);

    /**
     * A fresh object for a value that {@link #encode} gave.
     */
    Object decode(Encoded e);
}
