package kr.hirest.plugman.velocity.internals;

import com.github.benmanes.caffeine.cache.Cache;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.PermissionProvider;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * Player and console state that plugins leave behind: permission functions, boss bar listeners, the connection of a
 * player, click callbacks. All optional: an absent one switches off only the cleanup that needs it, and its accessor
 * throws {@link MissingInternalException}. A proxy class that has no public type is an {@code Object} here. Thread: a
 * player's field only from that player's event loop, the rest the engine thread.
 */
public final class PlayerHandles {
    private static final String PLAYER = Handles.P + "connection.client.ConnectedPlayer";
    private static final String CONSOLE = Handles.P + "console.VelocityConsole";
    private static final String CONNECTION = Handles.P + "connection.MinecraftConnection";
    private static final String CALLBACKS = Handles.P + "adventure.ClickCallbackManager";
    private static final String REGISTERED = Handles.P + "adventure.RegisteredCallback";
    private static final String BOSS_BAR = "net.kyori.adventure.bossbar.BossBarImpl";
    private static final String BOSS_BAR_VIEW = Handles.P + "adventure.VelocityBossBarImplementation";

    private final VarHandle permission;
    private final MethodHandle defaults;
    private final VarHandle bossBars;
    private final MethodHandle connection;
    private final VarHandle consolePermission;
    private final MethodHandle eventLoop;
    private final MethodHandle write;
    private final MethodHandle closed;
    private final MethodHandle protocol;
    private final MethodHandle channel;
    private final MethodHandle state;
    private final MethodHandle callbacks;
    private final VarHandle registrations;
    private final MethodHandle callback;
    private final VarHandle listeners;
    private final VarHandle viewBar;

    PlayerHandles(Handles h) {
        permission = h.field(PLAYER, "permissionFunction", false);
        defaults = h.staticGetter(PLAYER, "DEFAULT_PERMISSIONS", false);
        bossBars = h.field(PLAYER, "bossBars", false);
        connection = h.method(PLAYER, "getConnection", false);
        consolePermission = h.field(CONSOLE, "permissionFunction", false);
        eventLoop = h.method(CONNECTION, "eventLoop", false);
        write = h.method(CONNECTION, "write", false, "Object");
        closed = h.method(CONNECTION, "isClosed", false);
        protocol = h.method(CONNECTION, "getProtocolVersion", false);
        channel = h.method(CONNECTION, "getChannel", false);
        state = h.method(CONNECTION, "getState", false);
        callbacks = h.staticGetter(CALLBACKS, "INSTANCE", false);
        registrations = h.field(CALLBACKS, "registrations", false);
        callback = h.method(REGISTERED, "callback", false);
        listeners = h.field(BOSS_BAR, "listeners", false);
        viewBar = h.field(BOSS_BAR_VIEW, "bar", false);
    }

    // ---- permissions ----

    public PermissionFunction permissionFunction(Player player) {
        return (PermissionFunction) Handles.need(permission, PLAYER + "#permissionFunction").get(player);
    }

    /** Only on the player's event loop. */
    public void setPermissionFunction(Player player, PermissionFunction function) {
        Handles.need(permission, PLAYER + "#permissionFunction").setVolatile(player, function);
    }

    /** The provider a player gets when no plugin sets one. */
    public PermissionProvider defaultPermissions() {
        return (PermissionProvider) Handles.call(Handles.need(defaults, PLAYER + "#DEFAULT_PERMISSIONS"));
    }

    public PermissionFunction consolePermissionFunction(ConsoleCommandSource console) {
        return (PermissionFunction) Handles.need(consolePermission, CONSOLE + "#permissionFunction").get(console);
    }

    public void setConsolePermissionFunction(ConsoleCommandSource console, PermissionFunction function) {
        Handles.need(consolePermission, CONSOLE + "#permissionFunction").setVolatile(console, function);
    }

    // ---- connections ----

    /** The player's live set of boss bars; copy it before iterating. */
    @SuppressWarnings("unchecked")
    public Set<Object> bossBars(Player player) {
        return (Set<Object>) Handles.need(bossBars, PLAYER + "#bossBars").get(player);
    }

    /** The player's {@code MinecraftConnection}. */
    public Object connection(Player player) {
        return Handles.call(Handles.need(connection, PLAYER + "#getConnection"), player);
    }

    /** The netty event loop of the connection: the only thread that may touch the player's channel. */
    public Executor eventLoop(Object connection) {
        return (Executor) Handles.call(Handles.need(eventLoop, CONNECTION + "#eventLoop"), connection);
    }

    /** Writes a packet; returns the netty {@code ChannelFuture}. Event loop only. */
    public Object write(Object connection, Object packet) {
        return Handles.call(Handles.need(write, CONNECTION + "#write"), connection, packet);
    }

    public boolean isClosed(Object connection) {
        return (boolean) Handles.call(Handles.need(closed, CONNECTION + "#isClosed"), connection);
    }

    public ProtocolVersion protocolVersion(Object connection) {
        return (ProtocolVersion) Handles.call(Handles.need(protocol, CONNECTION + "#getProtocolVersion"), connection);
    }

    /** The netty {@code Channel}. */
    public Object channel(Object connection) {
        return Handles.call(Handles.need(channel, CONNECTION + "#getChannel"), connection);
    }

    /** The {@code StateRegistry} constant the connection is in. */
    public Object state(Object connection) {
        return Handles.call(Handles.need(state, CONNECTION + "#getState"), connection);
    }

    // ---- statics ----

    /** The proxy's click callback registry; its cache expires entries by time and holds the callbacks strongly. */
    public Cache<Object, Object> clickCallbacks() {
        return clickCallbacks(Handles.call(Handles.need(callbacks, CALLBACKS + "#INSTANCE")));
    }

    @SuppressWarnings("unchecked")
    private Cache<Object, Object> clickCallbacks(Object manager) {
        return (Cache<Object, Object>) Handles.need(registrations, CALLBACKS + "#registrations").get(manager);
    }

    /** The adventure callback (a plugin lambda) inside a registered callback. */
    public Object callbackOf(Object registered) {
        return Handles.call(Handles.need(callback, REGISTERED + "#callback"), registered);
    }

    /** The boss bar that one entry of a player's boss bar set shows ({@code VelocityBossBarImplementation}). */
    public Object barOf(Object view) {
        return Handles.need(viewBar, BOSS_BAR_VIEW + "#bar").get(view);
    }

    /** The listeners of a boss bar ({@code BossBarImpl}), live. */
    @SuppressWarnings("unchecked")
    public List<Object> bossBarListeners(Object bossBar) {
        return (List<Object>) Handles.need(listeners, BOSS_BAR + "#listeners").get(bossBar);
    }
}
