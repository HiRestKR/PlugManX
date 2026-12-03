package kr.hirest.plugman.core.command;

import java.util.Optional;
import java.util.UUID;

/**
 * The players who can see screens. Called on the main thread.
 */
@FunctionalInterface
public interface Viewers {
    /**
     * @return empty when the player is not online; the actor is used at once and not kept
     */
    Optional<Actor> find(UUID player);
}
