package kr.hirest.plugman.paper.registry;

import io.papermc.paper.registry.PaperRegistries;
import io.papermc.paper.registry.PaperRegistryAccess;
import kr.hirest.plugman.paper.check.RegistryInternals;
import net.minecraft.resources.ResourceKey;
import org.bukkit.craftbukkit.CraftRegistry;
import org.bukkit.craftbukkit.util.CraftNamespacedKey;

/** The API objects that the server keeps for registry entries. Main thread. */
interface ApiValues {
    ApiValues NONE = key -> {
    };

    /** Drops the API object of an entry that was taken out again; a thread may have asked for it during the write. */
    void forget(ResourceKey<?> key);

    @SuppressWarnings({"unchecked", "rawtypes"})
    static ApiValues live(RegistryInternals in) {
        return key -> {
            var entry = PaperRegistries.getEntry((ResourceKey) key.registryKey());
            if (entry == null) return;
            var registry = PaperRegistryAccess.instance().getRegistry(entry.apiKey());
            if (registry instanceof CraftRegistry<?, ?> craft) in.forgetApiValue(craft, CraftNamespacedKey.fromMinecraft(key.identifier()));
        };
    }
}
