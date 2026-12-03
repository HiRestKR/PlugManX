package kr.hirest.plugman.paper;

import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** {@link PaperPlatform.Server} on the public API. */
final class BukkitServer implements PaperPlatform.Server {
    private final Server server;
    private final Path dataFolder;
    private final String build;

    BukkitServer(Server server, Path dataFolder, String build) {
        this.server = Objects.requireNonNull(server, "server");
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.build = Objects.requireNonNull(build, "build");
    }

    @Override
    public List<Plugin> plugins() {
        return List.of(server.getPluginManager().getPlugins());
    }

    @Override
    public Path pluginsDirectory() {
        return server.getPluginsFolder().toPath();
    }

    @Override
    public Optional<Path> updateDirectory() {
        return server.getUpdateFolder().isBlank() ? Optional.empty() : Optional.of(server.getUpdateFolderFile().toPath());
    }

    @Override
    public Path dataDirectory() {
        return dataFolder;
    }

    @Override
    public String gameVersion() {
        return server.getMinecraftVersion();
    }

    @Override
    public String build() {
        return build;
    }

    @Override
    public boolean stopping() {
        return server.isStopping();
    }

    @Override
    public Optional<Player> player(UUID id) {
        return Optional.ofNullable(server.getPlayer(id));
    }
}
