package kr.hirest.plugman.core.model;

import java.util.Objects;

/**
 * How many things of one kind were cleaned. {@code what} is a key under {@code clean.*} of the messages.
 */
public record CleanCount(String what, int count) {
    public CleanCount {
        Objects.requireNonNull(what, "what");
    }
}
