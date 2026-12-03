package kr.hirest.plugman.core.platform;

/**
 * A time span that ends when it is closed.
 */
public interface Scope extends AutoCloseable {
    @Override
    void close();
}
