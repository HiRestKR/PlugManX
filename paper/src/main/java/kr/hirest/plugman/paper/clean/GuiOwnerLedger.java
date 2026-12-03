package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import kr.hirest.plugman.paper.engine.TargetRef;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Which plugins opened the inventory that a player is looking at (06 A-GUI, confirmed by spike S15): a plugin that opens
 * a GUI whose holder is null or belongs to the server cannot be found afterwards. On every {@code InventoryOpenEvent}
 * at MONITOR the plugin class loaders on the stack are recorded, also when the holder belongs to another plugin; the
 * entry goes at close and quit. At unload the engine closes every open view whose set holds a target loader.
 * Loaders are held weakly. A server method reference without a plugin frame leaves no trace (documented limit).
 * Events fire on the main thread; readers are on the main thread too.
 */
public final class GuiOwnerLedger implements Listener {
    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private final Object own = GuiOwnerLedger.class.getClassLoader();
    private final java.util.Map<UUID, Set<WeakReference<ClassLoader>>> owners = new ConcurrentHashMap<>();

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) {
        record(event.getPlayer().getUniqueId(), loadersOnStack());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void closed(InventoryCloseEvent event) {
        owners.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void left(PlayerQuitEvent event) {
        owners.remove(event.getPlayer().getUniqueId());
    }

    /** Replaces the entry of a player, or removes it when no plugin loader was found. */
    void record(UUID player, Collection<ClassLoader> loaders) {
        if (loaders.isEmpty()) {
            owners.remove(player);
            return;
        }
        owners.put(player, loaders.stream().map(WeakReference::new).collect(Collectors.toSet()));
    }

    /** True when a target loader is among those recorded for this player's open inventory. */
    public boolean openedBy(UUID player, TargetRef target) {
        var set = owners.get(player);
        if (set == null) return false;
        for (var ref : set) {
            var loader = ref.get();
            if (loader == null) continue;
            for (var own : target.loaders()) if (own == loader) return true;
        }
        return false;
    }

    /** Drops the entry of a player. */
    public void forget(UUID player) {
        owners.remove(player);
    }

    public int size() {
        return owners.size();
    }

    /** The plugin class loaders of the frames on the current stack, without PlugManX's own. */
    Collection<ClassLoader> loadersOnStack() {
        var found = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        WALKER.forEach(frame -> {
            var loader = frame.getDeclaringClass().getClassLoader();
            if (loader instanceof ConfiguredPluginClassLoader && loader != own) found.add(loader);
        });
        return found;
    }
}
