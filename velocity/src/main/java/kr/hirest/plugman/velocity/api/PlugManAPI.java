package kr.hirest.plugman.velocity.api;

import java.util.Optional;

/**
 * The public API of PlugManX on Velocity. A plugin is named by its main instance (or its container, once it has an
 * instance). Every method works on any thread.
 */
public final class PlugManAPI {
    private static final int API_VERSION = 2;

    private PlugManAPI() {
    }

    /**
     * 2 for PlugManX 1.0.0.
     */
    public static int apiVersion() {
        return API_VERSION;
    }

    /**
     * True from PREPARE to TRACK. Any thread.
     *
     * <p>True while an operation of PlugManX has been accepted and has not ended; false while PlugManX is not running.
     */
    public static boolean isOperationRunning() {
        var backend = PlugManBridge.backend();
        return backend != null && backend.operationRunning();
    }

    /**
     * One keeper per plugin; dropped when it is unloaded or disabled. False if null or taken.
     *
     * <p>The keeper is called before anything is unloaded, and only for a reload or restart of this plugin. It must not keep
     * the plugin alive after that: PlugManX drops its reference then.
     */
    public static boolean registerStateKeeper(Object plugin, StateKeeper keeper) {
        if (plugin == null) return false;
        if (keeper == null) return false;

        return PlugManBridge.KEEPERS.add(plugin, keeper);
    }

    /**
     * Values saved by the previous instance. Valid in the constructor, in {@code ProxyInitializeEvent} and in the post event;
     * empty afterwards.
     *
     * <p>Empty as well when the plugin saved nothing, was not reloaded by PlugManX, or PlugManX is not running.
     *
     * @param self the plugin's main instance, also inside its own constructor
     */
    public static Optional<HandedState> handedState(Object self) {
        var backend = PlugManBridge.backend();
        return backend == null || self == null ? Optional.empty() : backend.handedState(self);
    }
}
