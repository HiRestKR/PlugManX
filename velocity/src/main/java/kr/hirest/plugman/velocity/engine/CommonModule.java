package kr.hirest.plugman.velocity.engine;

import com.google.inject.AbstractModule;
import com.google.inject.name.Names;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;

import java.util.ArrayList;
import java.util.List;

/**
 * The bindings that every plugin gets at start besides its own: the proxy, its managers, and each plugin container by
 * name. As at start the virtual {@code velocity} plugin is left out and the new plugin's own container is in.
 */
final class CommonModule extends AbstractModule {
    private static final String VIRTUAL = "velocity";

    private final ProxyServer server;
    private final List<PluginContainer> containers = new ArrayList<>();

    CommonModule(ProxyServer server, PluginContainer own) {
        this.server = server;
        for (var container : server.getPluginManager().getPlugins()) {
            if (!container.getDescription().getId().equals(VIRTUAL)) containers.add(container);
        }
        containers.add(own);
    }

    @Override
    protected void configure() {
        bind(ProxyServer.class).toInstance(server);
        bind(PluginManager.class).toInstance(server.getPluginManager());
        bind(EventManager.class).toInstance(server.getEventManager());
        bind(CommandManager.class).toInstance(server.getCommandManager());
        for (var container : containers) {
            bind(PluginContainer.class).annotatedWith(Names.named(container.getDescription().getId())).toInstance(container);
        }
    }
}
