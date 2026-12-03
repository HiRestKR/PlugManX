package kr.hirest.plugman.core.ui;

import net.kyori.adventure.text.Component;

import java.util.Objects;
import java.util.Optional;

/**
 * A button and what it does.
 */
public record UiButton(Component label, Optional<Component> tooltip, UiAction action) {
    public UiButton {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(tooltip, "tooltip");
        Objects.requireNonNull(action, "action");
    }

    static UiButton of(Component label, UiAction action) {
        return new UiButton(label, Optional.empty(), action);
    }
}
