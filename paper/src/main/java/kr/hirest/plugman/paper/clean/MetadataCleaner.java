package kr.hirest.plugman.paper.clean;

import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.metadata.MetadataStoreBase;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Removes every metadata value that the target's plugin set, from the entity, player, world and block stores. The
 * stores offer no count, so this step reports none. Without a plugin instance nothing could have been stored. Main thread.
 */
public final class MetadataCleaner implements CleanStep {
    private final Supplier<? extends Collection<? extends MetadataStoreBase<?>>> stores;

    public MetadataCleaner(Supplier<? extends Collection<? extends MetadataStoreBase<?>>> stores) {
        this.stores = Objects.requireNonNull(stores, "stores");
    }

    /** The server's stores, and the block store of every world. */
    public static List<MetadataStoreBase<?>> liveStores() {
        var server = (CraftServer) Bukkit.getServer();
        var out = new ArrayList<MetadataStoreBase<?>>(List.of(server.getEntityMetadata(), server.getPlayerMetadata(), server.getWorldMetadata()));
        for (var world : Bukkit.getWorlds()) if (world instanceof CraftWorld craft) out.add(craft.getBlockMetadata());
        return out;
    }

    @Override
    public String name() {
        return "metadata";
    }

    @Override
    public void run(CleanRun run) {
        var plugin = run.target().plugin();
        if (plugin == null) return;
        for (var store : stores.get()) store.removeAll(plugin);
    }
}
