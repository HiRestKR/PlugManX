package kr.hirest.plugman.core.command;

import java.util.UUID;

/**
 * Opens the plugin screen of a player. Called on the main thread.
 */
@FunctionalInterface
public interface GuiOpener {
    /**
     * @return false when it could not be opened
     */
    boolean open(UUID player);
}
