package kr.hirest.plugman.paper.registry;

import kr.hirest.plugman.paper.check.RegistryInternals;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;

/**
 * Who is connected. Every open connection counts, also one that has only shaken hands, because it may become a login.
 *
 * @param players in the player list
 * @param open    connections of any phase
 * @param pending connections the server has not taken over yet
 */
record Connections(int players, int open, int pending) {
    /** Main thread. */
    static Connections now(RegistryInternals internals) {
        var server = MinecraftServer.getServer();
        var listener = server.getConnection();
        // Pending first: a connection that moves over in between is then counted as open.
        var pending = 0;
        for (var waiting : internals.pendingConnections(listener)) if (counts((Connection) waiting)) pending++;
        var open = 0;
        synchronized (listener.getConnections()) {
            for (var connection : listener.getConnections()) if (counts(connection)) open++;
        }
        return new Connections(server.getPlayerList().getPlayerCount(), open, pending);
    }

    /** Closed ones stay in the lists until the next tick. */
    private static boolean counts(Connection connection) {
        return connection.isConnecting() || connection.isConnected();
    }
}
