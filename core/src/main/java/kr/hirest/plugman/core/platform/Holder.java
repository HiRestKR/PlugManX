package kr.hirest.plugman.core.platform;

import java.util.Objects;

/**
 * Something that keeps an unloaded class loader alive.
 */
public record Holder(String where, String detail, boolean certain) {
    public Holder {
        Objects.requireNonNull(where, "where");
        Objects.requireNonNull(detail, "detail");
    }
}
