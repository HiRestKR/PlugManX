package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The server as core sees it. Methods without a thread note may be called from any thread; the implementation hops where
 * it must. Nothing here returns null.
 */
public interface Platform {
    /**
     * Main thread. When it is not ok, every operation is refused and the server stays untouched.
     */
    SelfCheck selfCheck();

    /**
     * Main thread. Snapshot in server order, with disabled plugins.
     */
    Collection<PluginInfo> plugins();

    /**
     * Main thread, once per plan: {@link #plugins}, and the platform may take the snapshots that the async parts of the
     * plan answer from (K29).
     */
    default Collection<PluginInfo> pluginsForPlan() {
        return plugins();
    }

    /**
     * Main thread.
     */
    Optional<PluginInfo> plugin(PluginId id);

    JarInspector inspector();

    Linkage linkage();

    Engine engine();

    Tasks tasks();

    LeakProbe leakProbe();

    Hooks hooks();

    StateTypes stateTypes();

    /**
     * Leaf and Paper only.
     */
    Optional<ScreenSink> screens();

    Path pluginsDirectory();

    Optional<Path> updateDirectory();

    Path dataDirectory();

    String gameVersion();

    String serverBuild();

    List<String> modrinthLoaders();

    String hangarPlatform();

    boolean stopping();

    /**
     * Any thread. When the running instance was loaded; the start of the JVM for plugins that came with the server start.
     */
    Instant loadedAt(PluginId id);

    /**
     * Main thread. Every command label with the plugin that owns it.
     */
    Map<String, PluginId> commandOwners();
}
