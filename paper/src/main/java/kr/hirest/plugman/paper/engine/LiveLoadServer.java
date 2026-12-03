package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.PluginInitializerManager;
import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.bootstrap.PluginBootstrapContextImpl;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.entrypoint.dependency.BootstrapMetaDependencyTree;
import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.entrypoint.DependencyContext;
import kr.hirest.plugman.paper.check.PluginLists;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/** {@link LoadServer} of the running server. Main thread. */
final class LiveLoadServer implements LoadServer {
    private final PluginLists lists;
    private final LifecycleHandlers handlers;
    private final EnableWindowListener.Source tables = EnableWindowListener.live();
    private final Runnable groups;

    /**
     * @param groups the concurrency fix of the class loader groups; does nothing when this server lacks the member,
     *               which the start line has reported
     */
    LiveLoadServer(PluginLists lists, LifecycleHandlers handlers, Runnable groups) {
        this.lists = Objects.requireNonNull(lists, "lists");
        this.handlers = Objects.requireNonNull(handlers, "handlers");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    @Override
    public Plugin plugin(String name) {
        return PaperPluginManagerImpl.getInstance().getPlugin(name);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void register(Providers providers) {
        if (providers.bootstrap() != null) {
            LaunchEntryPointHandler.INSTANCE.register(Entrypoint.BOOTSTRAPPER, (PluginProvider<PluginBootstrap>) providers.bootstrap());
        }
        LaunchEntryPointHandler.INSTANCE.register(Entrypoint.PLUGIN, (PluginProvider<JavaPlugin>) (PluginProvider<?>) providers.plugin());
    }

    @Override
    public DependencyContext bootstrapTree(Providers providers) {
        var tree = new BootstrapMetaDependencyTree();
        for (var provider : LaunchEntryPointHandler.INSTANCE.get(Entrypoint.BOOTSTRAPPER).getRegisteredProviders()) {
            if (provider == providers.bootstrap() || listed(provider.getMeta())) tree.add(provider.getMeta());
        }
        return tree;
    }

    /** By identity of the meta: a bootstrapper whose plugin failed to load stays registered but must not count. */
    private boolean listed(PluginMeta meta) {
        for (var plugin : lists.plugins()) if (plugin.getPluginMeta() == meta) return true;
        return false;
    }

    @Override
    public PluginBootstrapContextImpl bootstrapContext(PluginProvider<? extends PluginBootstrap> provider) {
        return PluginBootstrapContextImpl.create(provider, PluginInitializerManager.instance().pluginDirectoryPath());
    }

    @Override
    public void addToTree(PluginMeta meta) {
        lists.dependencyTree().add(meta);
    }

    @Override
    public DependencyContext tree() {
        return lists.dependencyTree();
    }

    @Override
    public void groupsChanged() {
        groups.run();
    }

    @Override
    public void list(Plugin plugin) {
        PaperPluginManagerImpl.getInstance().loadPlugin(plugin);
    }

    @Override
    public Permission permission(String name) {
        return PaperPluginManagerImpl.getInstance().getPermission(name);
    }

    @Override
    public void addPermissions(List<Permission> permissions) {
        PaperPluginManagerImpl.getInstance().addPermissions(permissions);
    }

    @Override
    public Collection<Permission> permissions() {
        return tables.permissions();
    }

    @Override
    public Collection<Plugin> enabledPlugins() {
        return lists.plugins().stream().filter(Plugin::isEnabled).toList();
    }

    @Override
    public Object recipeTable() {
        return MinecraftServer.getServer().getRecipeManager();
    }

    @Override
    public Collection<?> recipes() {
        return tables.recipes();
    }

    @Override
    public void enable(Plugin plugin) {
        PaperPluginManagerImpl.getInstance().enablePlugin(plugin);
    }

    @Override
    public Logger logger() {
        return Bukkit.getServer().getLogger();
    }

    @Override
    public Event serverLoadEvent() {
        return new ServerLoadEvent(ServerLoadEvent.LoadType.STARTUP);
    }

    @Override
    public RegisteredListener[] serverLoadListeners() {
        return ServerLoadEvent.getHandlerList().getRegisteredListeners();
    }

    @Override
    public void recomputeBlockFlag() {
        handlers.recomputeBlockFlag();
    }
}
