package kr.hirest.plugman.paper.testkit;

import io.papermc.paper.plugin.configuration.PluginMeta;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Plugins and metas for tests that have no server. A fake plugin compares by name, like {@code PluginBase}, so code that
 * compares plugins with {@code equals} instead of identity fails against it.
 */
public final class FakePlugins {
    private FakePlugins() {
    }

    public static PluginMeta meta(String name, Permission... permissions) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "getPermissions" -> List.of(permissions);
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "FakeMeta(" + name + ")";
            default -> method.isDefault() ? InvocationHandler.invokeDefault(proxy, method, args) : unsupported(method);
        };
        return (PluginMeta) Proxy.newProxyInstance(FakePlugins.class.getClassLoader(), new Class<?>[]{PluginMeta.class}, handler);
    }

    /** A meta with provided names and dependencies, as the dependency tree and the plugin list read them. */
    public static PluginMeta meta(String name, List<String> provided, List<String> depends, List<String> soft) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> name;
            case "getProvidedPlugins" -> provided;
            case "getPluginDependencies" -> depends;
            case "getPluginSoftDependencies" -> soft;
            case "getLoadBeforePlugins" -> List.of();
            case "getPermissions" -> List.of();
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "FakeMeta(" + name + ")";
            default -> method.isDefault() ? InvocationHandler.invokeDefault(proxy, method, args) : unsupported(method);
        };
        return (PluginMeta) Proxy.newProxyInstance(FakePlugins.class.getClassLoader(), new Class<?>[]{PluginMeta.class}, handler);
    }

    public static Plugin plugin(String name, Permission... permissions) {
        return plugin(meta(name, permissions));
    }

    public static Plugin plugin(PluginMeta meta) {
        var enabled = new AtomicBoolean(true);
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getName" -> meta.getName();
            case "getPluginMeta" -> meta;
            case "isEnabled" -> enabled.get();
            case "hashCode" -> meta.getName().hashCode();
            case "equals" -> args[0] instanceof Plugin other && other.getName().equals(meta.getName());
            case "toString" -> "FakePlugin(" + meta.getName() + ")";
            default -> method.isDefault() ? InvocationHandler.invokeDefault(proxy, method, args) : unsupported(method);
        };
        return (Plugin) Proxy.newProxyInstance(FakePlugins.class.getClassLoader(), new Class<?>[]{Plugin.class}, handler);
    }

    private static Object unsupported(Method method) {
        throw new UnsupportedOperationException(method.toString());
    }
}
