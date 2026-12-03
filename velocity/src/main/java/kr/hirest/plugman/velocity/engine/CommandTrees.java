package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.proxy.ProxyServer;

/**
 * Sends the players their command list again, once per operation that changed the proxy's commands. The proxy keeps no list
 * of the backend's commands, so without a kept copy of it a new list would take the backend's commands away from the client:
 * {@link #KEPT_BY_NOBODY} skips every player. Engine thread.
 */
public interface CommandTrees {
    /** @param skipped players who keep the list they have until they change the server */
    record Sent(int resent, int skipped) {
    }

    /** Skips everybody and counts them; commands work without a new list, only completion and colour are old. */
    CommandTrees KEPT_BY_NOBODY = server -> new Sent(0, server.getPlayerCount());

    Sent resend(ProxyServer server);
}
