package kr.hirest.plugman.core.ui;

import net.kyori.adventure.text.Component;

/**
 * A check box that starts unchecked.
 */
public record UiToggle(String key, Component label) {
    public static final String DATA = "data";
    public static final String FORCE = "force";
}
