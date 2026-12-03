package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginBootstrap;
import io.papermc.paper.plugin.bootstrap.PluginBootstrapContextImpl;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.entrypoint.DependencyContext;
import org.bukkit.event.Event;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;

import java.util.Collection;
import java.util.List;
import java.util.logging.Logger;

/**
 * Everything a load asks of the running server. {@link LiveLoadServer} is the only form that touches it; tests record
 * the calls. Main thread; what the server throws reaches the caller.
 */
interface LoadServer {
    /** The listed plugin that answers to this name, also by a provided name; or null. */
    Plugin plugin(String name);

    /** Adds the providers to the server's storages, bootstrapper first. */
    void register(Providers providers);

    /** A dependency tree of the loaded plugins that have a bootstrapper, plus this one. */
    DependencyContext bootstrapTree(Providers providers);

    PluginBootstrapContextImpl bootstrapContext(PluginProvider<? extends PluginBootstrap> provider);

    /** Adds the meta to the server's dependency tree. */
    void addToTree(PluginMeta meta);

    /** The server's dependency tree. */
    DependencyContext tree();

    /** A class loader group was made or remade: static groups get a list that can be read concurrently (06 A15). */
    void groupsChanged();

    /** Puts the new instance into the plugin list and the name table. */
    void list(Plugin plugin);

    /** The object registered under this name, or null. */
    Permission permission(String name);

    void addPermissions(List<Permission> permissions);

    /** Every registered permission object. */
    Collection<Permission> permissions();

    /** Every enabled plugin. */
    Collection<Plugin> enabledPlugins();

    /** Identity of the recipe table: a data reload makes a new one. */
    Object recipeTable();

    /** Every recipe holder. */
    Collection<?> recipes();

    /** The server's enable; it logs what the plugin throws and swallows it. */
    void enable(Plugin plugin);

    /** The logger on which {@link #enable} writes. */
    Logger logger();

    /** A new server load event of the start kind. */
    Event serverLoadEvent();

    /** The listeners of the server load event. */
    RegisteredListener[] serverLoadListeners();

    /** Makes the block-reloading flag match the registered lifecycle handlers. */
    void recomputeBlockFlag();
}
