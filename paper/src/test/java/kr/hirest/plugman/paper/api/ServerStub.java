package kr.hirest.plugman.paper.api;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

/**
 * A server that only answers {@code isPrimaryThread}, which is all a server event asks for when it is made. It is in place
 * only between {@link #disable} and the end of that call, then the singleton is what it was.
 */
public final class ServerStub {
    private ServerStub() {
    }

    /**
     * Makes the disable event of the plugin and hands it to the listener, as the plugin manager does.
     */
    public static void disable(Plugin plugin, DisableCleanup listener) throws ReflectiveOperationException {
        Field field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        var previous = field.get(null);
        field.set(null, Proxy.newProxyInstance(ServerStub.class.getClassLoader(), new Class<?>[]{Server.class}, (proxy, method, args) -> {
            if (method.getName().equals("isPrimaryThread")) return true;
            throw new UnsupportedOperationException(method.getName());
        }));
        try {
            listener.disabled(new PluginDisableEvent(plugin));
        } finally {
            field.set(null, previous);
        }
    }
}
