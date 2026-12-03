package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Linkage;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Everything of the platform that needs server internals. {@link ClosedParts} stands in when the self-check failed, so
 * that no class of the engine is linked then. Main thread, unless a method says otherwise.
 */
public interface ServerParts {
    /** The names a plugin depends on, by the rule of the jar inspector. */
    record Names(Set<PluginId> required, Set<PluginId> optional, Set<PluginId> loadBefore) {
    }

    /** Any thread. */
    JarInspector inspector();

    /** Any thread. */
    Linkage linkage();

    /** Any thread. */
    Engine engine();

    /** Any thread. */
    LeakProbe leakProbe();

    Names names(Plugin plugin);

    /** The plain and namespaced labels of every plugin. */
    Map<PluginId, List<String>> commands();

    /** Every label with the plugin that owns it. */
    Map<String, PluginId> commandOwners();

    /** Any thread. */
    Instant loadedAt(PluginId id);

    /** Takes the snapshots that other threads answer from. Called once per plan. */
    void refresh(Collection<Plugin> plugins);

    /** Listeners to register while PlugManX is enabled. */
    List<Listener> listeners();

    /** Once, after everything is wired. */
    void start(Collection<Plugin> plugins);

    /**
     * Once, when the start is over: prepares the first operation, while {@code idle} says that none runs. Any thread.
     *
     * @param idle main thread
     * @param plan what a plan asks the platform for; main thread, changes nothing
     */
    void warmUp(BooleanSupplier idle, Runnable plan);

    /** PlugManX is being disabled. A second call does nothing. */
    void close();
}
