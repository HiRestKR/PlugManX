package kr.hirest.plugman.velocity.tree;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.proxy.Player;
import kr.hirest.plugman.velocity.testkit.ProxyJar;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Players of the proxy's own classes without a socket: what is written to their channel is kept. */
final class TreePlayers implements AutoCloseable {
    /** @param written the packets in the order they were written, with the name of the thread */
    record Client(Player player, Object connection, List<Object> written, List<String> threads) {
        void state(String name) throws ReflectiveOperationException {
            for (var constant : ProxyJar.type("protocol.StateRegistry").getEnumConstants()) {
                if (((Enum<?>) constant).name().equals(name)) set(connection, "state", constant);
            }
        }

        /** A new connection to some server, as after a switch. */
        void server() throws ReflectiveOperationException {
            set(player, "connectedServer", allocate(ProxyJar.type("connection.backend.VelocityServerConnection")));
        }
    }

    private final ExecutorService loop = Executors.newSingleThreadExecutor(job -> Thread.ofPlatform().name("tree-event-loop").daemon().unstarted(job));

    Client client(ProtocolVersion version) throws ReflectiveOperationException {
        var written = new CopyOnWriteArrayList<>();
        var threads = new CopyOnWriteArrayList<String>();
        var loopType = Class.forName("io.netty.channel.EventLoop", false, ProxyJar.loader());
        var eventLoop = Proxy.newProxyInstance(ProxyJar.loader(), new Class<?>[] {loopType}, (proxy, method, args) -> {
            if (method.getName().equals("execute")) loop.execute((Runnable) args[0]);
            return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
        });
        var channelType = Class.forName("io.netty.channel.Channel", false, ProxyJar.loader());
        var channel = Proxy.newProxyInstance(ProxyJar.loader(), new Class<?>[] {channelType}, (proxy, method, args) -> switch (method.getName()) {
            case "eventLoop" -> eventLoop;
            case "isActive" -> true;
            case "writeAndFlush" -> {
                written.add(args[0]);
                threads.add(Thread.currentThread().getName());
                yield null;
            }
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> null;
        });
        var connection = allocate(ProxyJar.type("connection.MinecraftConnection"));
        set(connection, "channel", channel);
        set(connection, "protocolVersion", version);
        var player = allocate(ProxyJar.type("connection.client.ConnectedPlayer"));
        set(player, "connection", connection);
        set(player, "permissionFunction", PermissionFunction.ALWAYS_TRUE);
        var client = new Client((Player) player, connection, written, threads);
        client.state("PLAY");
        client.server();
        return client;
    }

    static Object allocate(Class<?> type) throws ReflectiveOperationException {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
    }

    static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Override
    public void close() {
        loop.shutdownNow();
    }

    static List<String> sorted(Iterable<String> names) {
        var list = new ArrayList<String>();
        names.forEach(list::add);
        list.sort(null);
        return list;
    }
}
