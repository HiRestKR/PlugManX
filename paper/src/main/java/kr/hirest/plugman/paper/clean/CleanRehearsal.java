package kr.hirest.plugman.paper.clean;

import com.google.common.graph.GraphBuilder;
import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.dependency.SimpleMetaDependencyTree;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.threadedregions.scheduler.AsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.plugin.SimplePluginManager;
import org.bukkit.plugin.messaging.StandardMessenger;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cleans up after a plugin that does not exist, in tables that are made here and forgotten here: what the cleaners do
 * when they find something is linked before the first plugin needs it. Of the server only the handler lists and the
 * lifecycle handlers are looked at, where nothing is the plugin's, and the event classes of PlugManX itself ({@link EventClassRehearsal}). Main thread.
 */
public final class CleanRehearsal {
    private static final List<String> NO_NAMES = List.of();

    private CleanRehearsal() {
    }

    /**
     * @param meta of a plugin that is not loaded
     */
    public static CleanReport run(PluginMeta meta, Internals in, LifecycleHandlers handlers) {
        EventClassRehearsal.run(meta, in);
        var plugin = plugin(meta);
        var target = new TargetRef(meta, plugin, List.of(new URLClassLoader(new URL[0], null)));
        var global = new FoliaGlobalRegionScheduler();
        global.runDelayed(plugin, task -> {
        }, 2);
        var capture = new DeadlineCapture(in.schedulers(), global);
        capture.capture(global.run(plugin, task -> {
        }));
        var lists = new HandlerListCleaner(ArrayList::new, loader -> true, (loader, name) -> null, () -> List.of(meta.getName()));
        var steps = new ArrayList<CleanStep>(List.of(lists.collect(), residual(in, handlers, plugin),
            new HiddenEntityReset(List::of, HashMap::new).capture(), new TaskCleaner(in.schedulers(), global, capture, List::of), permissions(in, meta),
            recipes(meta), new MetadataCleaner(List::of), new MapCleaner(List::of), new GoalCleaner(List::of), lists.remove()));
        steps.addAll(entries(in, meta, plugin));
        steps.add(new LoaderCloser(loader -> null, List::of, gone -> {
        }));
        return new Cleaner(steps, reason -> "").run(target);
    }

    private static CleanStep residual(Internals in, LifecycleHandlers handlers, Plugin plugin) {
        var messenger = new StandardMessenger();
        messenger.registerOutgoingPluginChannel(plugin, "plugman:warm-up");
        var task = nothing(BukkitTask.class, Map.of("getOwner", plugin));
        var bukkit = nothing(BukkitScheduler.class, Map.of("getPendingTasks", List.of(task)));
        var services = nothing(ServicesManager.class, Map.of("getRegistrations", List.of(), "getKnownServices", List.of()));
        return new ResidualDisable(new ResidualDisable.Server(bukkit, new FoliaGlobalRegionScheduler(), nothing(AsyncScheduler.class, Map.of()), services,
            messenger, List::of), in.misc(), handlers);
    }

    @SuppressWarnings("removal")
    private static CleanStep permissions(Internals in, PluginMeta meta) {
        var manager = new SimplePluginManager(null, null);
        var permission = new Permission(meta.getName(), PermissionDefault.TRUE);
        manager.permissions.put(meta.getName(), permission);
        manager.defaultPerms.get(true).add(permission);
        manager.defaultPerms.get(false).add(permission);
        return new PermissionCleaner(new PermissionStore.Direct(manager), in.entities(), List::of, name -> List.of(permission));
    }

    private static CleanStep recipes(PluginMeta meta) {
        var refresh = new RecipeRefresh(new RecipeRefresh.Table() {
            @Override
            public Object manager() {
                return meta;
            }

            @Override
            public Object derived() {
                return meta;
            }

            @Override
            public void refresh() {
            }
        });
        return new RecipeCleaner(new RecipeAccess() {
            @Override
            public List<RecipeSelector.Candidate> candidates() {
                return List.of(new RecipeSelector.Candidate(meta, meta.namespace(), true, meta));
            }

            @Override
            public int remove(List<RecipeSelector.Candidate> chosen) {
                refresh.removed();
                refresh.finish();
                return chosen.size();
            }
        }, name -> NO_NAMES, name -> NO_NAMES);
    }

    /** Provider, plugin list and dependency tree. */
    private static List<CleanStep> entries(Internals in, PluginMeta meta, Plugin plugin) {
        var provider = nothing(PluginProvider.class, Map.of("getMeta", meta));
        Collection<Object> providers = new ArrayList<>(List.of(provider));
        var plugins = new ArrayList<>(List.of(plugin));
        var names = new HashMap<>(Map.of(meta.getName(), plugin));
        var tree = new SimpleMetaDependencyTree(GraphBuilder.directed().build());
        tree.add(meta);
        return List.of(new ProviderCleaner(() -> List.of(providers)), new PluginListCleaner(new Object(), plugins, names),
            new DependencyTreeCleaner(() -> tree, in.plugins()::dependencies, () -> plugins));
    }

    private static Plugin plugin(PluginMeta meta) {
        return nothing(Plugin.class, Map.of("getName", meta.getName(), "getPluginMeta", meta, "isEnabled", true));
    }

    /** An object of the interface that does nothing and answers what it was told to. */
    private static <T> T nothing(Class<T> type, Map<String, Object> answers) {
        return type.cast(Proxy.newProxyInstance(CleanRehearsal.class.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> switch (method.getName()) {
            case "hashCode" -> System.identityHashCode(self);
            case "equals" -> self == args[0];
            case "toString" -> type.getSimpleName();
            default -> answers.get(method.getName());
        }));
    }
}
