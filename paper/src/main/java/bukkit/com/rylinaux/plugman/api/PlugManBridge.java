package bukkit.com.rylinaux.plugman.api;

import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Not API. Internal link between {@link PlugManAPI} and the running PlugManX, in this package only because
 * {@link PlugManAPI} has to be identical on every server platform. It can change or disappear in any release;
 * other plugins must use {@link PlugManAPI} instead.
 *
 * <p>The tables of registrations live here, so they exist before PlugManX is enabled. They are emptied when the platform
 * {@linkplain #uninstall removes its link}, and an entry leaves earlier when its plugin is {@linkplain #pluginDisabled
 * disabled}.
 */
@ApiStatus.Internal
public final class PlugManBridge {
    /**
     * Not API. What a platform answers for {@link PlugManAPI}.
     */
    public interface Backend {
        /** Any thread. */
        boolean operationRunning();

        /** Any thread. */
        boolean onMainThread();

        /** Main thread. Empty when the plugin has nothing to read now. */
        Optional<HandedState> handedState(Plugin self);
    }

    static final PluginTable<GentleUnload> GENTLE = new PluginTable<>();
    static final PluginTable<StateKeeper> KEEPERS = new PluginTable<>();
    private static volatile boolean on = false;
    private static volatile Backend backend;

    private PlugManBridge() {
    }

    /**
     * Not API. Called by the PlugManX main class when it is enabled and disabled.
     */
    public static void setOn(boolean on) {
        PlugManBridge.on = on;
    }

    static boolean isOn() {
        return PlugManBridge.on;
    }

    /**
     * Not API. From now on the API answers through this backend.
     */
    public static void install(Backend backend) {
        PlugManBridge.backend = Objects.requireNonNull(backend, "backend");
    }

    /**
     * Not API. Takes the backend away and empties the tables, if it is the one that is installed.
     */
    public static void uninstall(Backend backend) {
        if (PlugManBridge.backend != backend) return;
        PlugManBridge.backend = null;
        GENTLE.clear();
        KEEPERS.clear();
    }

    /**
     * Not API. The installed backend, or null.
     */
    static Backend backend() {
        return backend;
    }

    /**
     * Not API. The registered state keepers, a copy.
     */
    public static Map<Plugin, StateKeeper> stateKeepers() {
        return KEEPERS.copy();
    }

    /**
     * Not API. Takes everything a plugin registered away; called at the end of its {@code PluginDisableEvent}.
     */
    public static void pluginDisabled(Plugin plugin) {
        if (plugin == null) return;
        GENTLE.remove(plugin);
        KEEPERS.remove(plugin);
    }

    /**
     * Not API. Takes the registrations of every plugin away that is not in the collection (compared by identity).
     */
    public static void retainOnly(Collection<? extends Plugin> alive) {
        GENTLE.retain(alive);
        KEEPERS.retain(alive);
    }
}
