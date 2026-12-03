package kr.hirest.plugman.velocity.api;

import java.util.List;

/**
 * An operation of PlugManX is about to start. Fired through the proxy's event manager, not cancellable, only strings and
 * flags: a listener cannot pin a class loader through it. It is fired once per bundle (a reload of everything is several
 * bundles), after every refusal, so "pre" means it will happen: nothing is touched before this event, and the saving of
 * state follows it. PlugManX waits for the listeners, but at most 5 seconds.
 */
public final class PlugManPreOperationEvent {
    private final String operation;
    private final List<String> plugins;
    private final boolean data;
    private final boolean force;

    /**
     * Not API. Only PlugManX creates this event.
     */
    public PlugManPreOperationEvent(String operation, List<String> plugins, boolean data, boolean force) {
        this.operation = operation;
        this.plugins = List.copyOf(plugins);
        this.data = data;
        this.force = force;
    }

    /**
     * In lower case: load, unload, reload, enable, disable or restart.
     */
    public String operation() {
        return operation;
    }

    /**
     * The ids of the plugins of this bundle, in the order PlugManX works on them.
     */
    public List<String> plugins() {
        return plugins;
    }

    /**
     * Always false on the proxy, which has no data reload.
     */
    public boolean data() {
        return data;
    }

    /**
     * true when the operation runs with the force option.
     */
    public boolean force() {
        return force;
    }
}
