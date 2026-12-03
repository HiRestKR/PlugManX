package bukkit.com.rylinaux.plugman.api;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * An operation of PlugManX is about to start. Main thread, not cancellable, only strings and flags: a listener cannot pin a
 * class loader through it. It is fired once per bundle (a reload of everything is several bundles), after every refusal, so
 * "pre" means it will happen: nothing is touched before this event, and the saving of state follows it.
 */
public final class PlugManPreOperationEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String operation;
    private final List<String> plugins;
    private final boolean data;
    private final boolean force;

    /**
     * Not API. Only PlugManX creates this event.
     */
    @ApiStatus.Internal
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
     * The names of the plugins of this bundle, in the order PlugManX works on them.
     */
    public List<String> plugins() {
        return plugins;
    }

    /**
     * true when the data of the server is reloaded after the plugins.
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

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static @NotNull HandlerList getHandlerList() {
        return HANDLERS;
    }
}
