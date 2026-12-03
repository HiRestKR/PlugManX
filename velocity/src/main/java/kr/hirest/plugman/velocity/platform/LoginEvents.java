package kr.hirest.plugman.velocity.platform;

import java.util.Set;

/** The simple names of the events that the proxy fires one after the other while a player logs in or joins; a stuck handler holds the player. */
public final class LoginEvents {
    public static final Set<String> NAMES = Set.of("PreLoginEvent", "GameProfileRequestEvent", "PermissionsSetupEvent", "LoginEvent",
        "PostLoginEvent", "PlayerChooseInitialServerEvent", "ServerPreConnectEvent", "LoginLimitsEvent");

    private LoginEvents() {
    }
}
