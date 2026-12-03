package kr.hirest.plugman.core.command;

import net.kyori.adventure.text.Component;

import java.util.Optional;
import java.util.UUID;

/**
 * Who typed a command. Every method works on any thread. {@link #send} to somebody who left does nothing or throws; both
 * are fine. Core keeps an actor only until its command, or the operation it started, is over.
 */
public interface Actor {
    void send(Component line);

    /**
     * Whether the permission is granted. Core itself lets {@code plugman.admin} and the console do everything.
     */
    boolean has(String permission);

    boolean isConsole();

    /**
     * Empty for anything that is not a player.
     */
    Optional<UUID> player();

    String name();
}
