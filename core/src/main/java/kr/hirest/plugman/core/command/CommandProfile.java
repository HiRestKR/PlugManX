package kr.hirest.plugman.core.command;

import java.util.Objects;
import java.util.Optional;

/**
 * What differs between the platforms.
 *
 * @param label   the root command, as it is shown in usage and confirm texts
 * @param gui     Leaf and Paper only
 * @param data    whether {@code --data} exists; without it the flag is answered with refused.data-unsupported
 * @param viewers the players, when core itself opens the screens
 */
public record CommandProfile(String label, Optional<GuiOpener> gui, boolean data, Optional<Viewers> viewers) {
    public CommandProfile {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(gui, "gui");
        Objects.requireNonNull(viewers, "viewers");
    }

    public CommandProfile(String label, Optional<GuiOpener> gui, boolean data) {
        this(label, gui, data, Optional.empty());
    }

    public static CommandProfile withScreens(String label, boolean data, Viewers viewers) {
        return new CommandProfile(label, Optional.empty(), data, Optional.of(viewers));
    }

    public CommandProfile opening(GuiOpener opener) {
        return new CommandProfile(label, Optional.of(opener), data, viewers);
    }
}
