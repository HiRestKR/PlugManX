package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Describes loaded plugins. The kind follows the descriptor object of the server: only a plugin.yml plugin has a
 * {@link PluginDescriptionFile} as its meta. Protected are the plugins of the config and PlugManX itself, under every
 * name it answers to. Main thread.
 */
final class PaperPluginInfos {
    private final ServerParts parts;
    private final Supplier<Set<PluginId>> ignored;
    private final Set<PluginId> own;
    private final Path pluginsFolder;

    /**
     * @param ignored the protected plugins of the config, asked each time
     * @param own     the names of PlugManX
     */
    PaperPluginInfos(ServerParts parts, Supplier<Set<PluginId>> ignored, Set<PluginId> own, Path pluginsFolder) {
        this.parts = Objects.requireNonNull(parts, "parts");
        this.ignored = Objects.requireNonNull(ignored, "ignored");
        this.own = Set.copyOf(own);
        this.pluginsFolder = Objects.requireNonNull(pluginsFolder, "pluginsFolder");
    }

    /** In the order given. */
    List<PluginInfo> of(List<Plugin> plugins) {
        var commands = parts.commands();
        var kept = ignored.get();
        return plugins.stream().map(plugin -> info(plugin, commands.getOrDefault(new PluginId(plugin.getName()), List.of()), kept)).toList();
    }

    private PluginInfo info(Plugin plugin, List<String> commands, Set<PluginId> kept) {
        var meta = plugin.getPluginMeta();
        var id = new PluginId(plugin.getName());
        var names = parts.names(plugin);
        return new PluginInfo(id, Objects.requireNonNullElse(meta.getVersion(), ""), meta instanceof PluginDescriptionFile ? PluginKind.BUKKIT : PluginKind.PAPER,
            plugin.isEnabled() ? PluginState.ENABLED : PluginState.DISABLED, kept.contains(id) || own.contains(id), meta.getAuthors(),
            Objects.requireNonNullElse(meta.getDescription(), ""), PluginJars.of(plugin).orElseGet(() -> pluginsFolder.resolve(plugin.getName() + ".jar")),
            names.required(), names.optional(), names.loadBefore(), Set.copyOf(meta.getProvidedPlugins()), commands);
    }
}
