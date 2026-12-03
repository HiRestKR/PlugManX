package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.velocity.clean.Drain;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.platform.ClassIndex;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The class names that only one plugin has: no other plugin and not the proxy (06-amendments B13), so a stack frame with such
 * a name is that plugin's. Worked out on an async thread, because the index is kept packed. Also keeps the index up to date
 * after a load. Holds names only.
 */
final class ClassNames {
    private final ClassIndex index;
    private final PluginManager manager;
    private final PluginHandles plugins;
    private final Tasks tasks;
    private final ClassLoader proxy;
    private final Consumer<Throwable> failures;

    ClassNames(ClassIndex index, PluginManager manager, PluginHandles plugins, Tasks tasks, ClassLoader proxy, Consumer<Throwable> failures) {
        this.index = index;
        this.manager = manager;
        this.plugins = plugins;
        this.tasks = tasks;
        this.proxy = proxy;
        this.failures = failures;
    }

    /** Any thread. Completes with no names when they cannot be read, so nothing is taken for the plugin's. */
    CompletableFuture<Set<String>> unique(PluginId id, Path jar) {
        var future = new CompletableFuture<Set<String>>();
        try {
            tasks.async(() -> {
                try {
                    future.complete(read(id, jar));
                } catch (Throwable thrown) {
                    failures.accept(thrown);
                    future.complete(Set.of());
                }
            });
        } catch (IllegalStateException closed) {
            future.complete(Set.of());
        }
        return future;
    }

    private Set<String> read(PluginId id, Path jar) throws IOException {
        var own = index.has(id) ? index.names(id) : ClassIndex.namesIn(jar);
        var others = new ArrayList<Collection<String>>();
        for (var container : manager.getPlugins()) {
            var other = new PluginId(container.getDescription().getId());
            if (!other.equals(id)) others.add(index.names(other));
        }
        var unique = Drain.uniqueNames(own, others);
        unique.removeIf(name -> proxy.getResource(name.replace('.', '/') + ".class") != null);
        return unique;
    }

    /** Reads the names of a plugin that was just loaded. A plugin that is gone again by then leaves nothing. */
    void refresh(PluginId id) {
        try {
            tasks.async(() -> {
                try {
                    while (true) {
                        var loader = loaderOf(id);
                        if (loader != null) index.capture(id, loader);
                        else index.drop(id);
                        if (loaderOf(id) == loader) return;
                    }
                } catch (IOException | RuntimeException unreadable) {
                    failures.accept(unreadable);
                }
            });
        } catch (IllegalStateException closed) {
            index.drop(id);
        }
    }

    void drop(PluginId id) {
        index.drop(id);
    }

    private URLClassLoader loaderOf(PluginId id) {
        var loader = manager.getPlugin(id.name()).flatMap(container -> container.getInstance())
            .map(instance -> instance.getClass().getClassLoader()).orElse(null);
        return loader instanceof URLClassLoader urls && plugins.isPluginLoader(loader) ? urls : null;
    }
}
