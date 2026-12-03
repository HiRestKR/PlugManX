package kr.hirest.plugman.velocity.engine;

import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.velocitypowered.api.network.ListenerType;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The listener table of the real connection manager. */
class LiveEndpointsTest extends EngineTest {
    private static Object allocate(Class<?> type) throws ReflectiveOperationException {
        var unsafe = Class.forName("sun.misc.Unsafe");
        var field = unsafe.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return unsafe.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void everyBoundListenerIsOneEvent() throws Exception {
        var channelType = Class.forName("io.netty.channel.Channel", false, ProxyJar.loader());
        var channel = Proxy.newProxyInstance(ProxyJar.loader(), new Class<?>[] {channelType}, (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            default -> null;
        });
        var endpoint = ProxyJar.type("network.Endpoint").getConstructor(channelType, ListenerType.class);
        Multimap<Object, Object> table = HashMultimap.create();
        table.put(new InetSocketAddress("127.0.0.1", 25565), endpoint.newInstance(channel, ListenerType.MINECRAFT));
        table.put(new InetSocketAddress("127.0.0.1", 25566), endpoint.newInstance(channel, ListenerType.QUERY));
        var connections = allocate(ProxyJar.type("network.ConnectionManager"));
        set(connections, "endpoints", table);
        var server = allocate(ProxyJar.type("VelocityServer"));
        set(server, "cm", connections);

        var bound = new LiveEndpoints((ProxyServer) server, world.proxy.internals).get();
        assertEquals(Set.of("25565 Minecraft", "25566 Query"),
            bound.stream().map(event -> event.getAddress().getPort() + " " + event.getListenerType()).collect(Collectors.toSet()));
        assertEquals(2, bound.size());
    }

    @Test
    void aServerOfAnotherKindHasNone() {
        assertEquals(List.of(), new LiveEndpoints(world.proxy.server, world.proxy.internals).get());
    }
}
