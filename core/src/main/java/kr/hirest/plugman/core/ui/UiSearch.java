package kr.hirest.plugman.core.ui;

import net.kyori.adventure.text.Component;

/**
 * A text field. The initial text is never longer than the limit.
 */
public record UiSearch(String key, Component label, String initial, int maxLength) {
    /**
     * What the platform puts into {@link UiInputs#query}.
     */
    public static final String QUERY = "q";
}
