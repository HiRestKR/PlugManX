package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.velocity.internals.InternalsGate;

import java.net.URLClassLoader;
import java.util.function.Consumer;

/**
 * Captures the class names of every loaded plugin into a {@link ClassIndex}, once after the proxy has constructed all
 * plugins. Only plugins that a {@code PluginClassLoader} loaded count; the proxy itself has none. This class is used
 * only after the internals gate opened, because it asks the internals which loaders are plugin loaders. Async thread.
 */
public final class ClassIndexCapture {
    private ClassIndexCapture() {
    }

    /**
     * @param failures receives one throwable per plugin that could not be read; the others are still captured
     */
    public static void run(PluginManager manager, InternalsGate.Opened opened, ClassIndex index, Consumer<Throwable> failures) {
        var internals = opened.internals().orElse(null);
        if (internals == null) return;
        var plugins = internals.plugins();
        for (var container : manager.getPlugins()) {
            try {
                var loader = container.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
                if (loader instanceof URLClassLoader urls && plugins.isPluginLoader(loader)) {
                    index.capture(new PluginId(container.getDescription().getId()), urls);
                }
            } catch (Throwable thrown) {
                failures.accept(thrown);
            }
        }
    }
}
