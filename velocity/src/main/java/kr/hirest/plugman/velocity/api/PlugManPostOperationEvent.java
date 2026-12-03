package kr.hirest.plugman.velocity.api;

import java.util.List;
import java.util.Optional;

/**
 * An operation of PlugManX is over: everything is loaded or unloaded again, only the leak tracking and the report follow.
 * Fired through the proxy's event manager, not cancellable, only strings and flags. It is fired once per bundle, exactly once
 * for every {@link PlugManPreOperationEvent}; {@link PlugManAPI#handedState} still answers inside it. PlugManX waits for the
 * listeners, but at most 5 seconds.
 */
public final class PlugManPostOperationEvent {
    private final String operation;
    private final List<String> plugins;
    private final boolean success;
    private final boolean rolledBack;
    private final String failedPlugin;
    private final String failedStep;

    /**
     * Not API. Only PlugManX creates this event; the last two may be null.
     */
    public PlugManPostOperationEvent(String operation, List<String> plugins, boolean success, boolean rolledBack,
                                     String failedPlugin, String failedStep) {
        this.operation = operation;
        this.plugins = List.copyOf(plugins);
        this.success = success;
        this.rolledBack = rolledBack;
        this.failedPlugin = failedPlugin;
        this.failedStep = failedStep;
    }

    /**
     * In lower case: load, unload, reload, enable, disable or restart.
     */
    public String operation() {
        return operation;
    }

    /**
     * The same ids as in {@link PlugManPreOperationEvent#plugins()}.
     */
    public List<String> plugins() {
        return plugins;
    }

    /**
     * false when any step failed.
     */
    public boolean success() {
        return success;
    }

    /**
     * true when the old jars were loaded again after a failure.
     */
    public boolean rolledBack() {
        return rolledBack;
    }

    /**
     * The plugin of the first failure; empty when nothing failed or the failed step belongs to no single plugin.
     */
    public Optional<String> failedPlugin() {
        return Optional.ofNullable(failedPlugin);
    }

    /**
     * The step of the first failure in lower case, for example load or disable; empty when nothing failed.
     */
    public Optional<String> failedStep() {
        return Optional.ofNullable(failedStep);
    }
}
