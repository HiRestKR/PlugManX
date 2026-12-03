package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.velocity.internals.PacketHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Looks at the netty channel initializers of the proxy (the one for client connections and the one for backend connections):
 * an initializer that the target's class loader defined keeps that loader alive and runs for every new connection. It is
 * never removed (the previous one is not known); it is reported. A missing optional member switches the check off.
 * Engine thread; reads only.
 */
public final class ChannelInitializers {
    private static final String PREFIX = "com.velocitypowered.proxy.";
    private static final List<String> KEYS = List.of(PREFIX + "VelocityServer#cm", PREFIX + "network.ConnectionManager#serverChannelInitializer",
        PREFIX + "network.ConnectionManager#backendChannelInitializer", PREFIX + "network.ServerChannelInitializerHolder#initializer",
        PREFIX + "network.BackendChannelInitializerHolder#initializer");

    private final PacketHandles packets;
    private final ProxyServer server;
    private final boolean off;

    public ChannelInitializers(VelocityInternals internals, ProxyServer server) {
        packets = internals.packets();
        this.server = Objects.requireNonNull(server, "server");
        Set<String> absent = internals.absentOptional();
        off = KEYS.stream().anyMatch(absent::contains);
    }

    /** The class names of the initializers that {@code loader} defined, server side first. */
    public List<String> ownedBy(ClassLoader loader) {
        var found = new ArrayList<String>();
        if (off || !packets.isProxyServer(server)) return found;
        var connections = packets.connectionManager(server);
        var server = packets.serverInitializer(packets.serverChannelInitializerHolder(connections));
        var backend = packets.backendInitializer(packets.backendChannelInitializerHolder(connections));
        if (CleanTarget.ownedBy(loader, server)) found.add(server.getClass().getName());
        if (CleanTarget.ownedBy(loader, backend)) found.add(backend.getClass().getName());
        return found;
    }

    public int remaining(ClassLoader loader) {
        return ownedBy(loader).size();
    }

    /** One residue for each initializer of the target. */
    public int report(CleanTarget target, CleanLog log) {
        var found = new ArrayList<String>();
        log.guard(MessageKey.CLEAN_CHANNEL_INITIALIZERS, () -> found.addAll(ownedBy(target.loader())));
        for (var name : found) log.residue(MessageKey.RESIDUE_CHANNEL_INITIALIZER, name);
        return found.size();
    }
}
