package kr.hirest.plugman.paper.data;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.locks.Lock;
import java.util.function.Supplier;

/**
 * Which entries the registries of the running server hold, also those that a data reload replaces. Any thread; a forced
 * registry write is waited for.
 */
public final class LiveRegistriesView {
    private final Supplier<List<? extends HolderLookup.Provider>> providers;
    private final Lock read;

    LiveRegistriesView(Supplier<List<? extends HolderLookup.Provider>> providers, Lock read) {
        this.providers = Objects.requireNonNull(providers, "providers");
        this.read = Objects.requireNonNull(read, "read");
    }

    /** @param read the read side of the lock that a forced registry write takes */
    public static LiveRegistriesView live(Lock read) {
        return new LiveRegistriesView(() -> {
            var server = MinecraftServer.getServer();
            return List.of(server.registryAccess(), server.reloadableRegistries().lookup());
        }, read);
    }

    /**
     * @param registry id or path of the registry, for example {@code enchantment} or {@code minecraft:worldgen/biome}
     * @param key      id of the entry; without a namespace {@code minecraft} is meant
     * @return false also for names that are no valid ids
     */
    public boolean has(String registry, String key) {
        var registryId = Identifier.tryParse(registry);
        var id = Identifier.tryParse(key);
        if (registryId == null || id == null) return false;
        ResourceKey<Registry<Object>> registryKey = ResourceKey.createRegistryKey(registryId);
        var entry = ResourceKey.create(registryKey, id);
        read.lock();
        try {
            for (var provider : providers.get()) {
                var lookup = provider.lookup(registryKey);
                if (lookup.isPresent() && lookup.get().get(entry).isPresent()) return true;
            }
            return false;
        } finally {
            read.unlock();
        }
    }
}
