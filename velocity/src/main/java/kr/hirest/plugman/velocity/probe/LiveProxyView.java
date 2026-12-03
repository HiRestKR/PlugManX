package kr.hirest.plugman.velocity.probe;

import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.velocity.internals.PluginHandles;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The running proxy. The walk starts at the instance of every plugin without a depth limit (an injector that a plugin keeps
 * is reached from there) and at the proxy with one. The plugin list is thread safe. Any thread.
 */
final class LiveProxyView implements ProxyView {
    private static final int PROXY_DEPTH = 6;

    private final ProxyServer server;
    private final PluginHandles plugins;

    LiveProxyView(ProxyServer server, PluginHandles plugins) {
        this.server = Objects.requireNonNull(server, "server");
        this.plugins = Objects.requireNonNull(plugins, "plugins");
    }

    @Override
    public List<Thread> threads() {
        var group = Thread.currentThread().getThreadGroup();
        while (group.getParent() != null) group = group.getParent();
        for (var size = group.activeCount() + 32; ; size *= 2) {
            var threads = new Thread[size];
            var count = group.enumerate(threads, true);
            if (count < size) return Arrays.asList(threads).subList(0, count);
        }
    }

    @Override
    public Map<String, ClassLoader> pluginLoaders() {
        var loaders = new LinkedHashMap<String, ClassLoader>();
        for (var container : server.getPluginManager().getPlugins()) {
            var loader = container.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
            if (plugins.isPluginLoader(loader)) loaders.put(container.getDescription().getId(), loader);
        }
        return loaders;
    }

    @Override
    public List<WalkRoot> walkRoots() {
        var roots = new ArrayList<WalkRoot>();
        for (var container : server.getPluginManager().getPlugins()) {
            container.getInstance().ifPresent(instance -> roots.add(
                new WalkRoot(HolderText.ROOT_PLUGIN.text(container.getDescription().getId()), instance, WalkRoot.UNLIMITED)));
        }
        roots.add(new WalkRoot(HolderText.ROOT_PROXY.text(), server, PROXY_DEPTH));
        return roots;
    }
}
