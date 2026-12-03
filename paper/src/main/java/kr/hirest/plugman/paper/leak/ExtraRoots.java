package kr.hirest.plugman.paper.leak;

import org.bukkit.command.Command;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * More starts for the graph walk than the plugin instances: the objects that the server holds on behalf of plugins and
 * that belong to classes of plugins, namely the listener and executor of every registered event handler, the providers
 * of services, the executors and tab completers of commands, and the pending Bukkit tasks. Each is a start of its own,
 * labelled with the plugin it belongs to, so that an instance of its class is reached and with it the static fields of
 * that class, which hold the singletons and caches that a plugin keeps. Objects are only taken from the registries, never
 * called; objects of the server and the JDK are left out, and an object that is taken twice only once. Collecting is
 * bounded by {@link #MAX}. Off the main thread, like the walk.
 */
final class ExtraRoots {
    static final int MAX = 20_000;

    private final List<WalkRoot> roots = new ArrayList<>();
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    List<WalkRoot> roots() {
        return roots;
    }

    /** The listener and the executor of every entry. */
    void listeners(Collection<HandlerList> lists) {
        for (var list : lists) {
            for (var entry : list.getRegisteredListeners()) {
                if (!Trust.server(entry.getClass())) {
                    start(Names.of(entry), entry);
                    continue;
                }
                var plugin = Names.plugin(entry.getPlugin(), LoaderSet.none());
                object(plugin, entry.getListener());
                object(plugin, entry.getExecutor());
            }
        }
    }

    void services(ServicesManager manager) {
        for (var service : manager.getKnownServices()) {
            for (var registration : manager.getRegistrations(service)) {
                if (!Trust.server(registration.getClass())) {
                    start(Names.of(registration), registration);
                    continue;
                }
                object(Names.plugin(registration.getPlugin(), LoaderSet.none()), registration.getProvider());
            }
        }
    }

    /** The executor and the tab completer of a command of a plugin; any other command is a start itself. */
    void commands(Collection<? extends Command> commands) {
        for (var command : commands) {
            if (command instanceof PluginCommand plugin) {
                var name = Names.plugin(plugin.getPlugin(), LoaderSet.none());
                object(name, plugin.getExecutor());
                object(name, plugin.getTabCompleter());
            } else {
                object(Names.of(command), command);
            }
        }
    }

    /** The tasks themselves: they are server objects, and the walk reads the code object out of each. */
    void tasks(Collection<? extends BukkitTask> tasks) {
        for (var task : tasks) {
            if (Trust.server(task.getClass())) start(Names.plugin(task.getOwner(), LoaderSet.none()), task);
        }
    }

    private void object(String plugin, Object object) {
        if (object != null && !Trust.server(object.getClass())) start(plugin, object);
    }

    private void start(String plugin, Object object) {
        if (roots.size() < MAX && seen.add(object)) roots.add(new WalkRoot(HolderText.ROOT_PLUGIN.text(plugin), object, WalkRoot.UNLIMITED));
    }
}
