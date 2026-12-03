package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

import java.util.Optional;

/**
 * The proxy types a plugin may hand to its next instance, each as a text: Key and Component (Gson JSON, click and hover
 * callbacks are lost). Players and servers are not on the list. Engine thread.
 */
public final class VelocityStateTypes implements StateTypes {
    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    private final ClassLoader proxy = ProxyServer.class.getClassLoader();

    /** True for classes of the proxy, its libraries and the JDK: the class loader of the proxy API or one above it. */
    @Override
    public boolean isServerClass(Class<?> c) {
        var target = c.getClassLoader();
        if (target == null) return true;
        for (var loader = proxy; loader != null; loader = loader.getParent()) {
            if (loader == target) return true;
        }
        return false;
    }

    @Override
    public Optional<Encoded> encode(Object o) {
        if (o == null || !isServerClass(o.getClass())) return Optional.empty();
        return switch (o) {
            case Key key -> Optional.of(new Encoded("key", key.asString()));
            case Component component -> Optional.of(new Encoded("component", GSON.serialize(component)));
            default -> Optional.empty();
        };
    }

    /**
     * @throws IllegalArgumentException for an unknown type or a payload of the wrong shape
     */
    @Override
    public Object decode(Encoded e) {
        if (!(e.payload() instanceof String text)) throw new IllegalArgumentException("payload does not fit state type " + e.type());
        return switch (e.type()) {
            case "key" -> Key.key(text);
            case "component" -> GSON.deserialize(text);
            default -> throw new IllegalArgumentException("unknown state type " + e.type());
        };
    }
}
