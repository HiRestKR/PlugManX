package kr.hirest.plugman.paper.clean;

import io.papermc.paper.adventure.providers.ClickCallbackProviderImpl;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.MiscInternals;
import kr.hirest.plugman.paper.engine.TargetRef;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Removes callbacks whose code belongs to the target: chat click callbacks and dialog callbacks (each a table plus a
 * queue of callbacks not yet moved into it) and resource pack callbacks of every connection. A later click on such an
 * entry finds nothing and does nothing; no player is kicked. Main thread: these tables are filled and read there.
 */
public final class CallbackCleaner implements CleanStep {
    private final MiscInternals misc;
    private final Object chat;
    private final Object dialog;
    private final Supplier<? extends Collection<? extends Map<?, ?>>> packs;

    /**
     * @param packs the resource pack callback map of every connection, see {@link #livePackMaps()}
     */
    public CallbackCleaner(MiscInternals misc, Supplier<? extends Collection<? extends Map<?, ?>>> packs) {
        this(misc, ClickCallbackProviderImpl.ADVENTURE_CLICK_MANAGER, ClickCallbackProviderImpl.DIALOG_CLICK_MANAGER, packs);
    }

    CallbackCleaner(MiscInternals misc, Object chat, Object dialog, Supplier<? extends Collection<? extends Map<?, ?>>> packs) {
        this.misc = Objects.requireNonNull(misc, "misc");
        this.chat = Objects.requireNonNull(chat, "chat");
        this.dialog = Objects.requireNonNull(dialog, "dialog");
        this.packs = Objects.requireNonNull(packs, "packs");
    }

    /**
     * The resource pack callback maps of every connection that has one: players in the game and players still in the
     * configuration phase, whose callbacks sit in the map of their own packet listener.
     */
    public static List<Map<?, ?>> livePackMaps() {
        var listeners = new ArrayList<Object>();
        for (var connection : MinecraftServer.getServer().getConnection().getConnections()) listeners.add(connection.getPacketListener());
        return packMapsOf(listeners);
    }

    /** The callback map of every object that is a server packet listener with one. */
    static List<Map<?, ?>> packMapsOf(Collection<?> listeners) {
        var out = new ArrayList<Map<?, ?>>();
        for (var listener : listeners) if (listener instanceof ServerCommonPacketListenerImpl common) out.add(common.packCallbacks);
        return out;
    }

    @Override
    public String name() {
        return "callbacks";
    }

    @Override
    public void run(CleanRun run) {
        var target = run.target();
        var failures = new Failures();
        failures.attempt(() -> run.count(MessageKey.CLEAN_CLICK_CALLBACKS, clean(chat, target)));
        failures.attempt(() -> run.count(MessageKey.CLEAN_DIALOG_CALLBACKS, clean(dialog, target)));
        for (var map : packs.get()) failures.attempt(() -> run.count(MessageKey.CLEAN_PACK_CALLBACKS, removeOwned(map.values(), target)));
        failures.rethrow();
    }

    private int clean(Object manager, TargetRef target) {
        var stored = misc.clickCallbacks(manager).values();
        var waiting = misc.clickQueue(manager);
        return removeOwned(stored, target) + removeOwned(waiting, target);
    }

    private int removeOwned(Collection<?> entries, TargetRef target) {
        var before = entries.size();
        entries.removeIf(entry -> target.classOwned(unwrap(entry)));
        return before - entries.size();
    }

    /** A stored callback holds the plugin's callback object; a pack callback is the object itself. */
    private Object unwrap(Object entry) {
        return entry.getClass().getName().endsWith("StoredCallback") ? misc.storedCallback(entry) : entry;
    }
}
