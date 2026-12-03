package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.Hooks;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.platform.ScreenSink;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.platform.Tasks;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/** The proxy as core sees it. Links none of the proxy's internals itself; those parts come in {@link PlatformParts}. */
public final class VelocityPlatform implements Platform {
    private final ProxyServer server;
    private final SelfCheck selfCheck;
    private final PluginInfos infos;
    private final PlatformParts parts;
    private final Tasks tasks;
    private final Hooks hooks;
    private final Path pluginsDirectory;
    private final Path dataDirectory;
    private final BooleanSupplier stopping;
    private final JarInspector inspector = new VelocityJarInspector();
    private final StateTypes stateTypes = new VelocityStateTypes();

    /**
     * @param pluginsDirectory the proxy's plugin folder, as the proxy names it
     * @param stopping         whether the proxy has begun to stop
     */
    public VelocityPlatform(ProxyServer server, SelfCheck selfCheck, PluginInfos infos, PlatformParts parts, Tasks tasks, Hooks hooks,
                            Path pluginsDirectory, Path dataDirectory, BooleanSupplier stopping) {
        this.server = Objects.requireNonNull(server, "server");
        this.selfCheck = Objects.requireNonNull(selfCheck, "selfCheck");
        this.infos = Objects.requireNonNull(infos, "infos");
        this.parts = Objects.requireNonNull(parts, "parts");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.hooks = Objects.requireNonNull(hooks, "hooks");
        this.pluginsDirectory = Objects.requireNonNull(pluginsDirectory, "pluginsDirectory");
        this.dataDirectory = Objects.requireNonNull(dataDirectory, "dataDirectory");
        this.stopping = Objects.requireNonNull(stopping, "stopping");
    }

    @Override
    public SelfCheck selfCheck() {
        return selfCheck;
    }

    @Override
    public Collection<PluginInfo> plugins() {
        return infos.all();
    }

    @Override
    public Optional<PluginInfo> plugin(PluginId id) {
        return infos.find(id);
    }

    @Override
    public JarInspector inspector() {
        return inspector;
    }

    @Override
    public Linkage linkage() {
        return parts.linkage();
    }

    @Override
    public Engine engine() {
        return parts.engine();
    }

    @Override
    public Tasks tasks() {
        return tasks;
    }

    @Override
    public LeakProbe leakProbe() {
        return parts.leakProbe();
    }

    @Override
    public Hooks hooks() {
        return hooks;
    }

    @Override
    public StateTypes stateTypes() {
        return stateTypes;
    }

    @Override
    public Optional<ScreenSink> screens() {
        return Optional.empty();
    }

    @Override
    public Path pluginsDirectory() {
        return pluginsDirectory;
    }

    /** The proxy has no update folder. */
    @Override
    public Optional<Path> updateDirectory() {
        return Optional.empty();
    }

    @Override
    public Path dataDirectory() {
        return dataDirectory;
    }

    /** The newest game version the proxy speaks. */
    @Override
    public String gameVersion() {
        return ProtocolVersion.MAXIMUM_VERSION.getMostRecentSupportedVersion();
    }

    @Override
    public String serverBuild() {
        return selfCheck.verifiedAgainst();
    }

    @Override
    public List<String> modrinthLoaders() {
        return List.of("velocity");
    }

    @Override
    public String hangarPlatform() {
        return "VELOCITY";
    }

    @Override
    public boolean stopping() {
        return stopping.getAsBoolean();
    }

    @Override
    public Instant loadedAt(PluginId id) {
        return infos.loadedAt(id);
    }

    /** Aliases whose command names a plugin; a command without one belongs to nobody here. */
    @Override
    public Map<String, PluginId> commandOwners() {
        CommandManager commands = server.getCommandManager();
        PluginManager plugins = server.getPluginManager();
        var owners = new HashMap<String, PluginId>();
        for (var alias : commands.getAliases()) {
            var meta = commands.getCommandMeta(alias);
            if (meta == null || meta.getPlugin() == null) continue;
            plugins.fromInstance(meta.getPlugin()).ifPresent(owner -> owners.put(alias, new PluginId(owner.getDescription().getId())));
        }
        return owners;
    }
}
