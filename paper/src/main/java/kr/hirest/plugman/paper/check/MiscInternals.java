package kr.hirest.plugman.paper.check;

import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.Messenger;

import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Static registries and click callback tables that plugins fill and the server does not clean. All required, except
 * the outgoing plugin channels, which only the leak probe reads.
 */
public final class MiscInternals {
    private static final String HANDLER_LIST = "org.bukkit.event.HandlerList";
    private static final String SERIALIZATION = "org.bukkit.configuration.serialization.ConfigurationSerialization";
    private static final String CALLBACKS = "io.papermc.paper.adventure.providers.ClickCallbackProviderImpl$CallbackManager";
    private static final String STORED = "io.papermc.paper.adventure.providers.ClickCallbackProviderImpl$StoredCallback";
    private static final String MESSENGER = "org.bukkit.plugin.messaging.StandardMessenger";

    private final VarHandle allLists;
    private final VarHandle aliases;
    private final VarHandle callbacks;
    private final VarHandle queue;
    private final VarHandle stored;
    private final VarHandle outgoing;

    MiscInternals(Handles h) {
        allLists = h.field(HANDLER_LIST, "allLists", true);
        aliases = h.field(SERIALIZATION, "aliases", true);
        callbacks = h.field(CALLBACKS, "callbacks", true);
        queue = h.field(CALLBACKS, "queue", true);
        stored = h.field(STORED, "callback", true);
        outgoing = h.field(MESSENGER, "outgoingByPlugin", false);
    }

    /** Every event handler list ever created, live. Hold its monitor while changing it. */
    @SuppressWarnings("unchecked")
    public ArrayList<HandlerList> handlerLists() {
        return (ArrayList<HandlerList>) allLists.get();
    }

    /** Alias name to class for {@code ConfigurationSerializable} types, live. */
    @SuppressWarnings("unchecked")
    public Map<String, Class<? extends ConfigurationSerializable>> serializationAliases() {
        return (Map<String, Class<? extends ConfigurationSerializable>>)
            aliases.get();
    }

    /**
     * Click or dialog callbacks by id, live.
     *
     * @param manager {@code ClickCallbackProviderImpl.ADVENTURE_CLICK_MANAGER} or {@code DIALOG_CLICK_MANAGER}; their
     *                base class is not public
     */
    public Map<?, ?> clickCallbacks(Object manager) {
        return (Map<?, ?>) callbacks.get(manager);
    }

    /** Callbacks added but not yet moved into {@link #clickCallbacks}. */
    public Queue<?> clickQueue(Object manager) {
        return (Queue<?>) queue.get(manager);
    }

    /** The callback object (a plugin lambda) inside a stored callback. */
    public Object storedCallback(Object storedCallback) {
        return (Object) stored.get(storedCallback);
    }

    /**
     * Optional: the plugin channels each plugin registered for sending, as the messenger's own live map.
     *
     * @param messenger {@code Bukkit.getMessenger()}, a {@code StandardMessenger}
     * @throws MissingInternalException when this server has no such map
     */
    @SuppressWarnings("unchecked")
    public Map<Plugin, Set<String>> outgoingChannels(Messenger messenger) {
        return (Map<Plugin, Set<String>>) Handles.need(outgoing, MESSENGER + "#outgoingByPlugin").get(messenger);
    }
}
