package kr.hirest.plugman.velocity.api;

import java.util.Collection;
import java.util.Objects;
import java.util.Optional;

/**
 * Not API. Internal link between {@link PlugManAPI} and the running PlugManX. It can change or disappear in any release; other
 * plugins must use {@link PlugManAPI} instead.
 *
 * <p>The table of registrations lives here, so it exists before PlugManX is initialised. It is emptied when the platform
 * {@linkplain #uninstall removes its link}, and an entry leaves earlier when its plugin is {@linkplain #forget taken down}.
 */
public final class PlugManBridge {
    /**
     * Not API. What the platform answers for {@link PlugManAPI}. Any thread.
     */
    public interface Backend {
        boolean operationRunning();

        /** Empty when the plugin has nothing to read now. */
        Optional<HandedState> handedState(Object self);
    }

    static final KeeperTable KEEPERS = new KeeperTable();
    private static volatile Backend backend;

    private PlugManBridge() {
    }

    /**
     * Not API. From now on the API answers through this backend.
     */
    public static void install(Backend backend) {
        PlugManBridge.backend = Objects.requireNonNull(backend, "backend");
    }

    /**
     * Not API. Takes the backend away and empties the table, if it is the one that is installed.
     */
    public static void uninstall(Backend backend) {
        if (PlugManBridge.backend != backend) return;
        PlugManBridge.backend = null;
        KEEPERS.clear();
    }

    static Backend backend() {
        return backend;
    }

    /**
     * Not API. The keeper of the plugin with this class loader.
     */
    public static Optional<StateKeeper> stateKeeper(ClassLoader loader) {
        return KEEPERS.keeper(loader);
    }

    /**
     * Not API. Takes everything a plugin registered away; called when it is taken down.
     *
     * @return how many registrations there were
     */
    public static int forget(ClassLoader loader) {
        return KEEPERS.remove(loader);
    }

    /**
     * Not API. Takes the registrations of every plugin away whose class loader is not in the collection.
     */
    public static void retainOnly(Collection<ClassLoader> alive) {
        KEEPERS.retain(alive);
    }
}
