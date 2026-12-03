package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.PluginId;

import java.lang.ref.WeakReference;
import java.util.Optional;

/**
 * The plugin that is being loaded right now. The proxy does not know its instance while its constructor runs, but the
 * constructor may already ask for what the previous instance left. Holds the class loader weakly and only during the load.
 * Written by the engine thread, read by any thread.
 */
public final class LoadingPlugin {
    private record Now(PluginId id, WeakReference<ClassLoader> loader) {
    }

    private volatile Now now;

    public void begin(PluginId id, ClassLoader loader) {
        now = new Now(id, new WeakReference<>(loader));
    }

    public void end() {
        now = null;
    }

    /** The id when {@code loader} is the one of the plugin that is being loaded. */
    public Optional<PluginId> id(ClassLoader loader) {
        var current = now;
        return current != null && loader != null && current.loader.get() == loader ? Optional.of(current.id) : Optional.empty();
    }
}
