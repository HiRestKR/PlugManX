package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.EntrypointHandler;
import io.papermc.paper.plugin.provider.PluginProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Takes the providers of a jar from the server's file type without registering them anywhere. One object per jar, used
 * by one thread. {@link #register} never throws, so that the caller still gets the parent whose loader it must close; an
 * entry point that is neither plugin nor bootstrapper is remembered as {@link #unexpected()}.
 */
final class CapturingEntrypointHandler implements EntrypointHandler {
    private PluginProvider<JavaPlugin> plugin;
    private PluginProvider<PluginBootstrap> bootstrap;
    private String unexpected;

    @Override
    @SuppressWarnings("unchecked")
    public <T> void register(Entrypoint<T> entrypoint, PluginProvider<T> provider) {
        if (entrypoint == Entrypoint.PLUGIN) plugin = (PluginProvider<JavaPlugin>) provider;
        else if (entrypoint == Entrypoint.BOOTSTRAPPER) bootstrap = (PluginProvider<PluginBootstrap>) provider;
        else unexpected = String.valueOf(entrypoint);
    }

    @Override
    public void enter(Entrypoint<?> entrypoint) {
        throw new UnsupportedOperationException("providers are only captured, never entered");
    }

    /** Null when the file type registered none. */
    PluginProvider<JavaPlugin> plugin() {
        return plugin;
    }

    /** Null without a bootstrapper. */
    PluginProvider<PluginBootstrap> bootstrap() {
        return bootstrap;
    }

    /** Null when nothing unknown was registered. */
    String unexpected() {
        return unexpected;
    }
}
