package kr.hirest.plugman.core.platform;

import java.util.Objects;

/**
 * A server object turned into a value that no plugin class is part of.
 */
public record Encoded(String type, Object payload) {
    public Encoded {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
    }
}
