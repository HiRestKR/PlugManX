package kr.hirest.plugman.core.ui;

import java.util.Objects;

/**
 * What the fields of the screen held at a click. It comes from the client and may be anything.
 */
public record UiInputs(String query, boolean data, boolean force) {
    public static final UiInputs NONE = new UiInputs("", false, false);

    public UiInputs {
        Objects.requireNonNull(query, "query");
    }
}
