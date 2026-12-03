package kr.hirest.plugman.velocity.internals;

import com.google.common.collect.Multimap;
import com.velocitypowered.api.network.ListenerType;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.ChannelRegistrar;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.Map;

/**
 * The packet registry, the plugin message channels and the netty channel initializers. All optional: an absent one
 * switches off only what needs it, and its accessor throws {@link MissingInternalException}. The registry maps are
 * read by netty threads while they decode and encode, so a map is never changed in place: build a copy, then
 * {@code set...} it. Types without a public class are {@code Object}. Thread: the engine thread.
 */
public final class PacketHandles {
    private static final String CHANNELS = Handles.P + "util.VelocityChannelRegistrar";
    private static final String STATE = Handles.P + "protocol.StateRegistry";
    private static final String PACKETS = STATE + "$PacketRegistry";
    private static final String PROTOCOL = PACKETS + "$ProtocolRegistry";
    private static final String SERVER = Handles.P + "VelocityServer";
    private static final String CONNECTIONS = Handles.P + "network.ConnectionManager";
    private static final String ENDPOINT = Handles.P + "network.Endpoint";
    private static final String SERVER_INITIALIZER = Handles.P + "network.ServerChannelInitializerHolder";
    private static final String BACKEND_INITIALIZER = Handles.P + "network.BackendChannelInitializerHolder";
    private static final String INT_MAP = "io.netty.util.collection.IntObjectHashMap";
    private static final String CLASS_MAP = "it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap";

    private final VarHandle identifiers;
    private final MethodHandle setIdentifiers;
    private final VarHandle clientbound;
    private final VarHandle serverbound;
    private final VarHandle versions;
    private final VarHandle idToSupplier;
    private final VarHandle classToId;
    private final MethodHandle setIdToSupplier;
    private final MethodHandle setClassToId;
    private final MethodHandle newIdMap;
    private final MethodHandle newClassMap;
    private final VarHandle connections;
    private final VarHandle endpoints;
    private final VarHandle serverInitializer;
    private final VarHandle backendInitializer;
    private final MethodHandle endpointType;
    private final VarHandle serverHolder;
    private final VarHandle backendHolder;
    private final Class<?> stateType;
    private final Class<?> serverType;
    private final MethodHandle setDefaultReturn;
    private final MethodHandle getDefaultReturn;

    PacketHandles(Handles h) {
        identifiers = h.field(CHANNELS, "identifierMap", false);
        setIdentifiers = h.setter(CHANNELS, "identifierMap", false);
        clientbound = h.field(STATE, "clientbound", false);
        serverbound = h.field(STATE, "serverbound", false);
        versions = h.field(PACKETS, "versions", false);
        idToSupplier = h.field(PROTOCOL, "packetIdToSupplier", false);
        classToId = h.field(PROTOCOL, "packetClassToId", false);
        setIdToSupplier = h.setter(PROTOCOL, "packetIdToSupplier", false);
        setClassToId = h.setter(PROTOCOL, "packetClassToId", false);
        newIdMap = h.constructor(INT_MAP, false, "int", "float");
        newClassMap = h.constructor(CLASS_MAP, false, "int", "float");
        connections = h.field(SERVER, "cm", false);
        endpoints = h.field(CONNECTIONS, "endpoints", false);
        serverInitializer = h.field(CONNECTIONS, "serverChannelInitializer", false);
        backendInitializer = h.field(CONNECTIONS, "backendChannelInitializer", false);
        endpointType = h.method(ENDPOINT, "getType", false);
        serverHolder = h.field(SERVER_INITIALIZER, "initializer", false);
        backendHolder = h.field(BACKEND_INITIALIZER, "initializer", false);
        stateType = optionalType(h, STATE);
        serverType = optionalType(h, SERVER);
        setDefaultReturn = h.method(CLASS_MAP, "defaultReturnValue", false, "int");
        getDefaultReturn = h.method(CLASS_MAP, "defaultReturnValue", false);
    }

    private static Class<?> optionalType(Handles h, String name) {
        try {
            return h.type(name);
        } catch (MissingInternalException absent) {
            return null;
        }
    }

    // ---- plugin message channels ----

    /** Registered channel identifiers by id, live. */
    @SuppressWarnings("unchecked")
    public Map<String, ChannelIdentifier> identifierMap(ChannelRegistrar registrar) {
        return (Map<String, ChannelIdentifier>) Handles.need(identifiers, CHANNELS + "#identifierMap").get(registrar);
    }

    public void setIdentifierMap(ChannelRegistrar registrar, Map<String, ChannelIdentifier> map) {
        Handles.call(Handles.need(setIdentifiers, CHANNELS + "#identifierMap="), registrar, map);
    }

    // ---- packet registry ----

    /** Whether {@code server} is the proxy's own {@code VelocityServer} (a stand-in server has no connection manager). */
    public boolean isProxyServer(Object server) {
        return serverType != null && serverType.isInstance(server);
    }

    /** Every {@code StateRegistry} constant. */
    public Object[] states() {
        return Handles.need(stateType, STATE).getEnumConstants();
    }

    /** The value an {@code Object2IntMap} answers for a key it does not hold. */
    public int defaultReturn(Object classMap) {
        return (int) Handles.call(Handles.need(getDefaultReturn, CLASS_MAP + "#defaultReturnValue"), classMap);
    }

    public void setDefaultReturn(Object classMap, int value) {
        Handles.call(Handles.need(setDefaultReturn, CLASS_MAP + "#defaultReturnValue="), classMap, value);
    }

    /** The {@code PacketRegistry} of a {@code StateRegistry} constant, client bound. */
    public Object clientbound(Object state) {
        return Handles.need(clientbound, STATE + "#clientbound").get(state);
    }

    public Object serverbound(Object state) {
        return Handles.need(serverbound, STATE + "#serverbound").get(state);
    }

    /** The {@code ProtocolRegistry} of a packet registry by protocol version, live. */
    @SuppressWarnings("unchecked")
    public Map<Object, Object> versions(Object packetRegistry) {
        return (Map<Object, Object>) Handles.need(versions, PACKETS + "#versions").get(packetRegistry);
    }

    /** Packet id to supplier ({@code IntObjectMap}) of a protocol registry. */
    public Object packetIdToSupplier(Object protocolRegistry) {
        return Handles.need(idToSupplier, PROTOCOL + "#packetIdToSupplier").get(protocolRegistry);
    }

    /** Packet class to id ({@code Object2IntMap}) of a protocol registry. */
    public Object packetClassToId(Object protocolRegistry) {
        return Handles.need(classToId, PROTOCOL + "#packetClassToId").get(protocolRegistry);
    }

    public void setPacketIdToSupplier(Object protocolRegistry, Object map) {
        Handles.call(Handles.need(setIdToSupplier, PROTOCOL + "#packetIdToSupplier="), protocolRegistry, map);
    }

    public void setPacketClassToId(Object protocolRegistry, Object map) {
        Handles.call(Handles.need(setClassToId, PROTOCOL + "#packetClassToId="), protocolRegistry, map);
    }

    /** An empty {@code IntObjectHashMap} with the proxy's capacity and load factor. */
    public Object newIdMap(int capacity, float loadFactor) {
        return Handles.call(Handles.need(newIdMap, INT_MAP + "#<init>"), capacity, loadFactor);
    }

    /** An empty {@code Object2IntOpenHashMap}; the caller sets its default return value. */
    public Object newClassMap(int capacity, float loadFactor) {
        return Handles.call(Handles.need(newClassMap, CLASS_MAP + "#<init>"), capacity, loadFactor);
    }

    // ---- network ----

    /** The proxy's {@code ConnectionManager}. */
    public Object connectionManager(ProxyServer server) {
        return Handles.need(connections, SERVER + "#cm").get(server);
    }

    /** Listener endpoints, live. */
    @SuppressWarnings("unchecked")
    public Multimap<Object, Object> endpoints(Object connectionManager) {
        return (Multimap<Object, Object>) Handles.need(endpoints, CONNECTIONS + "#endpoints").get(connectionManager);
    }

    public ListenerType endpointType(Object endpoint) {
        return (ListenerType) Handles.call(Handles.need(endpointType, ENDPOINT + "#getType"), endpoint);
    }

    /** The holder of the channel initializer for client connections. */
    public Object serverChannelInitializerHolder(Object connectionManager) {
        return Handles.need(serverInitializer, CONNECTIONS + "#serverChannelInitializer").get(connectionManager);
    }

    public Object backendChannelInitializerHolder(Object connectionManager) {
        return Handles.need(backendInitializer, CONNECTIONS + "#backendChannelInitializer").get(connectionManager);
    }

    /** The netty {@code ChannelInitializer} a server channel initializer holder holds now. */
    public Object serverInitializer(Object holder) {
        return Handles.need(serverHolder, SERVER_INITIALIZER + "#initializer").get(holder);
    }

    public Object backendInitializer(Object holder) {
        return Handles.need(backendHolder, BACKEND_INITIALIZER + "#initializer").get(holder);
    }
}
