package kr.hirest.plugman.paper;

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
import kr.hirest.plugman.paper.ui.DialogRenderer;
import kr.hirest.plugman.paper.ui.DialogScreens;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The Paper server as core sees it. Server answers come through {@link Server} and the parts, so this class links nothing
 * that a failed self-check would lack. Threads as the contract says.
 */
final class PaperPlatform implements Platform {
    /** The public API of the server, as far as the platform needs it. */
    interface Server {
        /** In server order, with disabled plugins. */
        List<Plugin> plugins();

        Path pluginsDirectory();

        Optional<Path> updateDirectory();

        Path dataDirectory();

        String gameVersion();

        String build();

        boolean stopping();

        /** Empty when not online. Any thread; nobody keeps the player. */
        Optional<Player> player(UUID id);
    }

    private final Server server;
    private final ServerParts parts;
    private final SelfCheck check;
    private final Tasks tasks;
    private final PaperPluginInfos infos;
    private final ScreenSink screens;
    private final StateTypes stateTypes = new PaperStateTypes();
    private final Hooks hooks;

    PaperPlatform(Server server, ServerParts parts, SelfCheck check, Tasks tasks, PaperPluginInfos infos) {
        this(server, parts, check, tasks, infos, new PaperHooks());
    }

    PaperPlatform(Server server, ServerParts parts, SelfCheck check, Tasks tasks, PaperPluginInfos infos, Hooks hooks) {
        this.hooks = Objects.requireNonNull(hooks, "hooks");
        this.server = Objects.requireNonNull(server, "server");
        this.parts = Objects.requireNonNull(parts, "parts");
        this.check = Objects.requireNonNull(check, "check");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.infos = Objects.requireNonNull(infos, "infos");
        screens = new DialogScreens(tasks, server::player, DialogRenderer::dialog);
    }

    @Override
    public SelfCheck selfCheck() {
        return check;
    }

    @Override
    public Collection<PluginInfo> plugins() {
        return infos.of(server.plugins());
    }

    /** Takes the snapshots for the async parts of the plan. */
    @Override
    public Collection<PluginInfo> pluginsForPlan() {
        var plugins = server.plugins();
        parts.refresh(plugins);
        return infos.of(plugins);
    }

    @Override
    public Optional<PluginInfo> plugin(PluginId id) {
        return infos.of(server.plugins().stream().filter(plugin -> new PluginId(plugin.getName()).equals(id)).toList()).stream().findFirst();
    }

    @Override
    public JarInspector inspector() {
        return parts.inspector();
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
        return Optional.of(screens);
    }

    @Override
    public Path pluginsDirectory() {
        return server.pluginsDirectory();
    }

    @Override
    public Optional<Path> updateDirectory() {
        return server.updateDirectory();
    }

    @Override
    public Path dataDirectory() {
        return server.dataDirectory();
    }

    @Override
    public String gameVersion() {
        return server.gameVersion();
    }

    @Override
    public String serverBuild() {
        return server.build();
    }

    @Override
    public List<String> modrinthLoaders() {
        return List.of("paper", "spigot", "bukkit");
    }

    @Override
    public String hangarPlatform() {
        return "PAPER";
    }

    @Override
    public boolean stopping() {
        return server.stopping();
    }

    @Override
    public Instant loadedAt(PluginId id) {
        return parts.loadedAt(id);
    }

    @Override
    public Map<String, PluginId> commandOwners() {
        return parts.commandOwners();
    }
}
