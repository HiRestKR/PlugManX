package kr.hirest.plugman.velocity.testkit;

import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Players and a console of the real proxy classes without a server or a socket: instances made without a constructor, with
 * the few fields the cleaners read set by hand. The connection's channel is a stand-in whose event loop is one thread of
 * this class, so a write that must happen on an event loop can be told from one that does not. Test only.
 */
public final class FakePlayers implements AutoCloseable {
    private final ExecutorService loop = Executors.newSingleThreadExecutor(runnable -> {
        var thread = new Thread(runnable, "fake-event-loop");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicInteger loopTasks = new AtomicInteger();
    private final Object eventLoop;
    private final Object unsafe;

    public FakePlayers() throws ReflectiveOperationException {
        var loopType = Class.forName("io.netty.channel.EventLoop", false, ProxyJar.loader());
        eventLoop = Proxy.newProxyInstance(ProxyJar.loader(), new Class<?>[] {loopType}, (proxy, method, args) -> {
            if (method.getName().equals("execute")) {
                loopTasks.incrementAndGet();
                loop.execute((Runnable) args[0]);
                return null;
            }
            return ProxyWorld.defaultValue(method.getReturnType(), false);
        });
        var unsafeType = Class.forName("sun.misc.Unsafe");
        var field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        unsafe = field.get(null);
    }

    /** How many tasks the stand-in event loop was given. */
    public int loopTasks() {
        return loopTasks.get();
    }

    /** The executor behind the stand-in event loop, for a test that must keep it busy. */
    public ExecutorService loop() {
        return loop;
    }

    /** A player whose permission function is {@code function} (null for none) and who has no boss bars. */
    public Player player(PermissionFunction function) throws ReflectiveOperationException {
        var channelType = Class.forName("io.netty.channel.Channel", false, ProxyJar.loader());
        var channel = Proxy.newProxyInstance(ProxyJar.loader(), new Class<?>[] {channelType}, (proxy, method, args) -> switch (method.getName()) {
            case "eventLoop" -> eventLoop;
            case "isActive" -> true;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "channel(test)";
            default -> ProxyWorld.defaultValue(method.getReturnType(), false);
        });
        var connectionType = ProxyJar.type("connection.MinecraftConnection");
        var connection = allocate(connectionType);
        set(connectionType, connection, "channel", channel);
        var playerType = ProxyJar.type("connection.client.ConnectedPlayer");
        var player = allocate(playerType);
        set(playerType, player, "connection", connection);
        set(playerType, player, "bossBars", new HashSet<>());
        set(playerType, player, "permissionFunction", function);
        return (Player) player;
    }

    /** A console of the proxy's class with this permission function. */
    public ConsoleCommandSource console(PermissionFunction function) throws ReflectiveOperationException {
        var type = ProxyJar.type("console.VelocityConsole");
        var console = allocate(type);
        set(type, console, "permissionFunction", function);
        return (ConsoleCommandSource) console;
    }

    /** The set of boss bar views of a player, to add to. */
    @SuppressWarnings("unchecked")
    public static java.util.Set<Object> bossBars(Player player) throws ReflectiveOperationException {
        var field = ProxyJar.type("connection.client.ConnectedPlayer").getDeclaredField("bossBars");
        field.setAccessible(true);
        return (java.util.Set<Object>) field.get(player);
    }

    private Object allocate(Class<?> type) throws ReflectiveOperationException {
        return Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, type);
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Override
    public void close() {
        loop.shutdownNow();
    }
}
