package kr.hirest.plugman.paper.registry;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.configuration.PluginMeta;
import kr.hirest.plugman.paper.testkit.FakePlugins;

import java.lang.reflect.Proxy;

/** A bootstrap context that can own lifecycle handlers. Two of the same name are different owners. */
final class Contexts {
    private Contexts() {
    }

    static BootstrapContext of(String name) {
        var fake = FakePlugins.meta(name);
        var meta = (PluginMeta) Proxy.newProxyInstance(Contexts.class.getClassLoader(), new Class<?>[]{PluginMeta.class},
            (proxy, method, args) -> method.getName().equals("getDisplayName") ? name : method.invoke(fake, args));
        return (BootstrapContext) Proxy.newProxyInstance(Contexts.class.getClassLoader(), new Class<?>[]{BootstrapContext.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getPluginMeta" -> meta;
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == args[0];
                case "toString" -> "FakeBootstrap(" + name + ")";
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }
}
