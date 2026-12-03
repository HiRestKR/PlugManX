package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** The listeners the proxy has bound, as the events it fired for them. Empty when the proxy lacks the members. Engine thread. */
record LiveEndpoints(ProxyServer server, VelocityInternals internals) implements Supplier<List<ListenerBoundEvent>> {
    private static final String P = "com.velocitypowered.proxy.";
    private static final Set<String> NEEDED = Set.of(P + "VelocityServer#cm", P + "network.ConnectionManager#endpoints", P + "network.Endpoint#getType");
    private static final int TRIES = 5;

    @Override
    public List<ListenerBoundEvent> get() {
        var packets = internals.packets();
        if (internals.absentOptional().stream().anyMatch(NEEDED::contains) || !packets.isProxyServer(server)) return List.of();
        var bound = new ArrayList<ListenerBoundEvent>();
        for (var entry : copy(packets.endpoints(packets.connectionManager(server)).entries())) {
            bound.add(new ListenerBoundEvent((InetSocketAddress) entry.getKey(), packets.endpointType(entry.getValue())));
        }
        return bound;
    }

    private static <T> List<T> copy(java.util.Collection<T> live) {
        for (var attempt = 1; ; attempt++) {
            try {
                return new ArrayList<>(live);
            } catch (ConcurrentModificationException changing) {
                if (attempt == TRIES) throw changing;
            }
        }
    }
}
