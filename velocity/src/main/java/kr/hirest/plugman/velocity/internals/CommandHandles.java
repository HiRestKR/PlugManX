package kr.hirest.plugman.velocity.internals;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.RootCommandNode;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.network.ProtocolVersion;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;

/**
 * The command manager of the proxy: the alias table, the dispatcher and its lock, the wrapper that hides a plugin's
 * brigadier command, and (optional) the pieces that build the command tree packet. Thread: the engine thread. The
 * dispatcher and the table change only under {@link #lock}.
 */
public final class CommandHandles {
    private static final String MANAGER = Handles.P + "command.VelocityCommandManager";
    private static final String WRAPPER = Handles.P + "command.brigadier.VelocityBrigadierCommandWrapper";
    private static final String INJECTOR = Handles.P + "command.CommandGraphInjector";
    private static final String PACKET = Handles.P + "protocol.packet.AvailableCommandsPacket";
    private static final String UNPOOLED = "io.netty.buffer.Unpooled";
    private static final String BUFFER = "io.netty.buffer.ByteBuf";
    private static final String DIRECTION = Handles.P + "protocol.ProtocolUtils$Direction";
    private static final String CONFIGURATION = Handles.P + "config.VelocityConfiguration";
    private static final String SIMPLE = Handles.P + "command.registrar.SimpleCommandRegistrar";
    private static final String RAW = Handles.P + "command.registrar.RawCommandRegistrar";
    private static final String META_BUILDER = Handles.P + "command.VelocityCommandMeta$Builder";

    private final Class<?> wrapperType;
    private final VarHandle metas;
    private final VarHandle dispatcher;
    private final VarHandle lock;
    private final VarHandle delegate;
    private final MethodHandle registrant;
    private final MethodHandle getInjector;
    private final MethodHandle inject;
    private final MethodHandle newPacket;
    private final VarHandle rootNode;
    private final MethodHandle encode;
    private final MethodHandle decode;
    private final MethodHandle clientbound;
    private final MethodHandle newBuffer;
    private final MethodHandle wrap;
    private final MethodHandle readable;
    private final MethodHandle readBytes;
    private final MethodHandle announce;
    private final MethodHandle newSimple;
    private final MethodHandle newRaw;
    private final MethodHandle registerSimple;
    private final MethodHandle registerRaw;
    private final MethodHandle newMetaBuilder;

    CommandHandles(Handles h) {
        wrapperType = h.type(WRAPPER);
        metas = h.field(MANAGER, "commandMetas", true);
        dispatcher = h.field(MANAGER, "dispatcher", true);
        lock = h.field(MANAGER, "lock", true);
        delegate = h.field(WRAPPER, "delegate", true);
        registrant = h.method(WRAPPER, "registrant", true);
        getInjector = h.method(MANAGER, "getInjector", false);
        inject = h.method(INJECTOR, "inject", false, "RootCommandNode", "Object");
        newPacket = h.constructor(PACKET, false);
        rootNode = h.field(PACKET, "rootNode", false);
        encode = h.method(PACKET, "encode", false, "ByteBuf", "Direction", "ProtocolVersion");
        decode = h.method(PACKET, "decode", false, "ByteBuf", "Direction", "ProtocolVersion");
        newBuffer = h.method(UNPOOLED, "buffer", false);
        wrap = h.method(UNPOOLED, "wrappedBuffer", false, "byte[]");
        readable = h.method(BUFFER, "readableBytes", false);
        readBytes = h.method(BUFFER, "readBytes", false, "byte[]");
        clientbound = h.staticGetter(DIRECTION, "CLIENTBOUND", false);
        announce = h.method(CONFIGURATION, "isAnnounceProxyCommands", false);
        newSimple = h.constructor(SIMPLE, false, "RootCommandNode", "Lock");
        newRaw = h.constructor(RAW, false, "RootCommandNode", "Lock");
        registerSimple = h.method(SIMPLE, "register", false, "CommandMeta", "InvocableCommand");
        registerRaw = h.method(RAW, "register", false, "CommandMeta", "InvocableCommand");
        newMetaBuilder = h.constructor(META_BUILDER, false, "String");
    }

    /** Command meta by alias (lower case), live. Hold {@link #lock} while changing it. */
    @SuppressWarnings("unchecked")
    public Map<String, CommandMeta> commandMetas(CommandManager manager) {
        return (Map<String, CommandMeta>) metas.get(manager);
    }

    @SuppressWarnings("unchecked")
    public CommandDispatcher<CommandSource> dispatcher(CommandManager manager) {
        return (CommandDispatcher<CommandSource>) dispatcher.get(manager);
    }

    /** Write lock of this lock before the dispatcher or the table is changed; it is reentrant. */
    public ReadWriteLock lock(CommandManager manager) {
        return (ReadWriteLock) lock.get(manager);
    }

    /** Whether {@code command} is the proxy's wrapper of a plugin's brigadier command. */
    public boolean isWrapper(Object command) {
        return wrapperType.isInstance(command);
    }

    @SuppressWarnings("unchecked")
    public Command<CommandSource> delegate(Object wrapper) {
        return (Command<CommandSource>) delegate.get(wrapper);
    }

    /** The plugin object or container that registered the wrapped command. */
    public Object registrant(Object wrapper) {
        return Handles.call(registrant, wrapper);
    }

    // ---- command tree packet (optional) ----

    /** The proxy's {@code CommandGraphInjector}. */
    public Object injector(CommandManager manager) {
        return Handles.call(Handles.need(getInjector, MANAGER + "#getInjector"), manager);
    }

    /** Adds the proxy's commands for {@code player} to {@code root}. */
    public void inject(Object injector, RootCommandNode<CommandSource> root, Object player) {
        Handles.call(Handles.need(inject, INJECTOR + "#inject"), injector, root, player);
    }

    public Object newAvailableCommands() {
        return Handles.call(Handles.need(newPacket, PACKET + "#<init>"));
    }

    public void setRootNode(Object packet, RootCommandNode<CommandSource> root) {
        Handles.need(rootNode, PACKET + "#rootNode").set(packet, root);
    }

    @SuppressWarnings("unchecked")
    public RootCommandNode<CommandSource> rootNode(Object packet) {
        return (RootCommandNode<CommandSource>) Handles.need(rootNode, PACKET + "#rootNode").get(packet);
    }

    /** An empty netty {@code ByteBuf} on the heap. */
    public Object newBuffer() {
        return Handles.call(Handles.need(newBuffer, UNPOOLED + "#buffer"));
    }

    /** A netty {@code ByteBuf} over these bytes. */
    public Object buffer(byte[] bytes) {
        return Handles.call(Handles.need(wrap, UNPOOLED + "#wrappedBuffer"), (Object) bytes);
    }

    /** The bytes that are left to read in a netty {@code ByteBuf}. */
    public byte[] bytes(Object buffer) {
        var bytes = new byte[(int) Handles.call(Handles.need(readable, BUFFER + "#readableBytes"), buffer)];
        Handles.call(Handles.need(readBytes, BUFFER + "#readBytes"), buffer, bytes);
        return bytes;
    }

    /** @param buffer a netty {@code ByteBuf} */
    public void encode(Object packet, Object buffer, Object direction, ProtocolVersion version) {
        Handles.call(Handles.need(encode, PACKET + "#encode"), packet, buffer, direction, version);
    }

    /** @param buffer a netty {@code ByteBuf} */
    public void decode(Object packet, Object buffer, Object direction, ProtocolVersion version) {
        Handles.call(Handles.need(decode, PACKET + "#decode"), packet, buffer, direction, version);
    }

    /** {@code ProtocolUtils.Direction.CLIENTBOUND}. */
    public Object clientbound() {
        return Handles.call(Handles.need(clientbound, DIRECTION + "#CLIENTBOUND"));
    }

    // ---- the proxy's own simple and raw command registrars (optional), for the self-check of the command owner test ----

    /** A {@code SimpleCommandRegistrar} that registers into {@code root} only. */
    public Object newSimpleRegistrar(RootCommandNode<CommandSource> root, Lock lock) {
        return Handles.call(Handles.need(newSimple, SIMPLE + "#<init>"), root, lock);
    }

    public Object newRawRegistrar(RootCommandNode<CommandSource> root, Lock lock) {
        return Handles.call(Handles.need(newRaw, RAW + "#<init>"), root, lock);
    }

    /** @param command a {@code SimpleCommand} */
    public void registerSimple(Object registrar, CommandMeta meta, Object command) {
        Handles.call(Handles.need(registerSimple, SIMPLE + "#register"), registrar, meta, command);
    }

    /** @param command a {@code RawCommand} */
    public void registerRaw(Object registrar, CommandMeta meta, Object command) {
        Handles.call(Handles.need(registerRaw, RAW + "#register"), registrar, meta, command);
    }

    /** The proxy's own builder of a command meta for {@code alias}. */
    public CommandMeta.Builder newMetaBuilder(String alias) {
        return (CommandMeta.Builder) Handles.call(Handles.need(newMetaBuilder, META_BUILDER + "#<init>"), alias);
    }

    /** {@code announce-proxy-commands} of a {@code VelocityConfiguration}. */
    public boolean announceProxyCommands(Object configuration) {
        return (boolean) Handles.call(Handles.need(announce, CONFIGURATION + "#isAnnounceProxyCommands"), configuration);
    }
}
