package kr.hirest.plugman.velocity.testkit;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.plugin.meta.PluginDependency;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.util.ProxyVersion;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/** Small stand-ins for the parts of the proxy API that tests read. */
public final class Fakes {
    private Fakes() {
    }

    /** A plugin description with the fields the tests care about. */
    public record Description(String id, String version, String description, List<String> authors,
                              List<PluginDependency> dependencies, Collection<String> provided, Path source) implements PluginDescription {
        public Description(String id) {
            this(id, null, null, List.of(), List.of(), List.of(), null);
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public Optional<String> getVersion() {
            return Optional.ofNullable(version);
        }

        @Override
        public Optional<String> getDescription() {
            return Optional.ofNullable(description);
        }

        @Override
        public List<String> getAuthors() {
            return authors;
        }

        @Override
        public Collection<PluginDependency> getDependencies() {
            return dependencies;
        }

        @Override
        public Collection<String> getProvidedIds() {
            return provided;
        }

        @Override
        public Optional<Path> getSource() {
            return Optional.ofNullable(source);
        }
    }

    public record Container(PluginDescription description, Object instance, ExecutorService executor) implements PluginContainer {
        public Container(String id, Object instance) {
            this(new Description(id), instance, null);
        }

        @Override
        public PluginDescription getDescription() {
            return description;
        }

        @Override
        public Optional<?> getInstance() {
            return Optional.ofNullable(instance);
        }

        @Override
        public ExecutorService getExecutorService() {
            return executor;
        }
    }

    /** A plugin manager over a fixed list of containers. */
    public static final class Manager implements PluginManager {
        private final Map<String, PluginContainer> byId = new LinkedHashMap<>();

        public Manager(PluginContainer... containers) {
            for (var container : containers) byId.put(container.getDescription().getId(), container);
        }

        @Override
        public Optional<PluginContainer> fromInstance(Object instance) {
            return byId.values().stream().filter(c -> c.getInstance().orElse(null) == instance).findFirst();
        }

        @Override
        public Optional<PluginContainer> getPlugin(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Collection<PluginContainer> getPlugins() {
            return List.copyOf(byId.values());
        }

        @Override
        public boolean isLoaded(String id) {
            return byId.containsKey(id);
        }

        @Override
        public void addToClasspath(Object plugin, Path path) {
            throw new UnsupportedOperationException();
        }
    }

    /** A command manager that knows only these aliases, each owned by a plugin object. */
    public static CommandManager commands(Map<String, Object> ownerByAlias) {
        return (CommandManager) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {CommandManager.class}, (p, m, a) -> switch (m.getName()) {
            case "getAliases" -> new ArrayList<>(ownerByAlias.keySet());
            case "getCommandMeta" -> (CommandMeta) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {CommandMeta.class},
                (q, n, b) -> n.getName().equals("getPlugin") ? ownerByAlias.get((String) a[0]) : null);
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    /** A proxy server that answers only version, plugin manager and channel registrar. */
    public static ProxyServer server(String version, PluginManager manager, Object registrar) {
        return (ProxyServer) Proxy.newProxyInstance(Fakes.class.getClassLoader(), new Class<?>[] {ProxyServer.class}, (p, m, a) -> switch (m.getName()) {
            case "getVersion" -> new ProxyVersion("Velocity", "test", version);
            case "getPluginManager" -> manager;
            case "getChannelRegistrar" -> registrar;
            case "getEventManager" -> null;
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }
}
