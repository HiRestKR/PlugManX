package kr.hirest.plugman.paper.check;

import io.papermc.paper.plugin.entrypoint.dependency.MetaDependencyTree;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;
import org.bukkit.plugin.Plugin;

import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The plugin list, the name table, the dependency tree and the lifecycle handler registry of the server. Main thread
 * only; the lists are the server's live objects. Every handle here is required.
 */
public final class PluginLists {
    private final VarHandle instanceManager;
    private final VarHandle plugins;
    private final VarHandle lookupNames;
    private final VarHandle dependencyTree;
    private final VarHandle dependencies;
    private final VarHandle lifecycleTypes;
    private final VarHandle blockReloading;
    private final VarHandle permissionManager;

    PluginLists(Handles h) {
        var manager = Handles.named("io.papermc.paper.plugin.manager.PaperPluginInstanceManager");
        instanceManager = h.field(PaperPluginManagerImpl.class, "instanceManager", true);
        plugins = h.field(manager, "plugins", true);
        lookupNames = h.field(manager, "lookupNames", true);
        dependencyTree = h.field(manager, "dependencyTree", true);
        dependencies = h.field(MetaDependencyTree.class, "dependencies", true);
        lifecycleTypes = h.field(LifecycleEventRunner.class, "lifecycleEventTypes", true);
        blockReloading = h.field(LifecycleEventRunner.class, "blockPluginReloading", true);
        permissionManager = h.field(PaperPluginManagerImpl.class, "permissionManager", true);
    }

    /**
     * The server's plugin instance manager, whose class is not public: only a lock for {@code synchronized}, since
     * the server guards the plugin list with it.
     */
    public Object instanceManager() {
        return (Object) instanceManager.get(PaperPluginManagerImpl.getInstance());
    }

    /** Live list of all loaded plugins. Hold {@link #instanceManager()} while changing it. */
    @SuppressWarnings("unchecked")
    public List<Plugin> plugins() {
        return (List<Plugin>) plugins.get(instanceManager());
    }

    /** Live map of lower-case names and provided names to plugins. */
    @SuppressWarnings("unchecked")
    public Map<String, Plugin> lookupNames() {
        return (Map<String, Plugin>) lookupNames.get(instanceManager());
    }

    public MetaDependencyTree dependencyTree() {
        return (MetaDependencyTree) dependencyTree.get(instanceManager());
    }

    /** Names the tree treats as provided. */
    @SuppressWarnings("unchecked")
    public Set<String> dependencies(MetaDependencyTree tree) {
        return (Set<String>) dependencies.get(tree);
    }

    /** Every lifecycle event type that was created; live. */
    @SuppressWarnings("unchecked")
    public List<LifecycleEventType<?, ?, ?>> lifecycleEventTypes() {
        return (List<LifecycleEventType<?, ?, ?>>) lifecycleTypes.get(LifecycleEventRunner.INSTANCE);
    }

    public boolean blockPluginReloading() {
        return (boolean) blockReloading.get(LifecycleEventRunner.INSTANCE);
    }

    public void blockPluginReloading(boolean value) {
        blockReloading.set(LifecycleEventRunner.INSTANCE, value);
    }

    /**
     * The permission manager the server uses: the {@code SimplePluginManager} itself or an override. Callers only
     * compare its class, which is why the type stays open.
     */
    public Object permissionManager() {
        return (Object) permissionManager.get(PaperPluginManagerImpl.getInstance());
    }
}
