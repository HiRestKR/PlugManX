package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Codec;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventRunner;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.registry.PaperRegistries;
import io.papermc.paper.registry.PaperRegistryBuilder;
import io.papermc.paper.registry.PaperRegistryListenerManager;
import io.papermc.paper.registry.data.util.Conversions;
import io.papermc.paper.registry.entry.RegistryEntryMeta;
import io.papermc.paper.registry.event.RegistryComposeEvent;
import io.papermc.paper.registry.event.RegistryComposeEventImpl;
import io.papermc.paper.registry.event.RegistryEventMap;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Keyed;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The registry events of the server. The server's own freeze listeners are never run again: they would run the handlers
 * of every plugin. Instead each compose event type that the owner has a handler for is called with a recorder and a
 * filter on the owner's identity. Main thread.
 */
final class ServerRegistries implements ComposeSource {
    private final LifecycleHandlers handlers;
    private final Supplier<? extends RegistryAccess> access;
    private final Supplier<Conversions> conversions;

    ServerRegistries(LifecycleHandlers handlers, Supplier<? extends RegistryAccess> access, Supplier<Conversions> conversions) {
        this.handlers = Objects.requireNonNull(handlers, "handlers");
        this.access = Objects.requireNonNull(access, "access");
        this.conversions = Objects.requireNonNull(conversions, "conversions");
    }

    static ServerRegistries live(LifecycleHandlers handlers) {
        return new ServerRegistries(handlers, () -> MinecraftServer.getServer().registryAccess(), Conversions::global);
    }

    @Override
    public List<Recording<?>> record(BootstrapContext owner) throws RegistryRefusedException {
        var own = ownTypes(owner);
        var out = new ArrayList<Recording<?>>();
        if (own.isEmpty()) return out;
        for (var entry : access.get().registries().toList()) {
            var meta = buildable(entry.key(), PaperRegistryListenerManager.INSTANCE.composeEventType, own);
            if (meta.isPresent()) out.add(fire(owner, entry.value(), meta.get()));
        }
        return out;
    }

    @Override
    public List<String> entryAddRegistries(BootstrapContext owner) {
        var own = ownTypes(owner);
        if (own.isEmpty()) return List.of();
        var out = new ArrayList<String>();
        for (var entry : access.get().registries().toList()) {
            var key = entry.key();
            if (buildable(key, PaperRegistryListenerManager.INSTANCE.valueAddEventTypes, own).isPresent()) out.add(key.identifier().toString());
        }
        return out.stream().sorted().toList();
    }

    private Set<LifecycleEventType<?, ?, ?>> ownTypes(BootstrapContext owner) {
        Set<LifecycleEventType<?, ?, ?>> types = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var handler : handlers.ownedBy(candidate -> candidate == owner)) types.add(handler.type());
        return types;
    }

    /** The builder meta of a registry whose event type in {@code events} is one of {@code own}. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional<RegistryEntryMeta.Buildable> buildable(ResourceKey<?> key, RegistryEventMap events, Set<LifecycleEventType<?, ?, ?>> own) {
        var entry = PaperRegistries.getEntry((ResourceKey) key);
        if (entry == null || !(entry.meta() instanceof RegistryEntryMeta.Buildable meta)) return Optional.empty();
        if (!events.hasHandlers(meta.apiKey()) || !own.contains(events.getEventType(meta.apiKey()))) return Optional.empty();
        return Optional.of(meta);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Recording<?> fire(BootstrapContext owner, Registry<?> registry, RegistryEntryMeta.Buildable meta) throws RegistryRefusedException {
        return fireTyped(owner, (MappedRegistry) registry, meta);
    }

    private <M, A extends Keyed, B extends PaperRegistryBuilder<M, A>> Recording<M> fireTyped(BootstrapContext owner, MappedRegistry<M> registry, RegistryEntryMeta.Buildable<M, A, B> meta) throws RegistryRefusedException {
        var recorder = new RecordingRegistry<>(registry, meta.builderFiller(), conversions.get());
        LifecycleEventType<BootstrapContext, RegistryComposeEvent<A, B>, ?> type = PaperRegistryListenerManager.INSTANCE.composeEventType.getEventType(meta.apiKey());
        try {
            LifecycleEventRunner.INSTANCE.callEvent(type, new RegistryComposeEventImpl<>(meta.apiKey(), recorder, conversions.get()), candidate -> candidate == owner);
        } catch (RuntimeException e) {
            var label = registry.key().identifier().toString();
            throw new RegistryRefusedException(Kind.HANDLER_FAILED, List.of(label), e, DataProblem.HANDLER_FAILED, label, DataProblem.cause(e));
        } finally {
            recorder.close();
        }
        return new Recording<>(registry, codec(registry.key()), recorder.entries());
    }

    /** The codec of the data files, from the list the server itself loads its registries with. */
    @SuppressWarnings("unchecked")
    static <M> Optional<Codec<M>> codec(ResourceKey<? extends Registry<M>> key) {
        for (var data : RegistryDataLoader.WORLD_REGISTRIES) {
            if (data.key().equals(key)) return Optional.of((Codec<M>) data.elementCodec());
        }
        return Optional.empty();
    }
}
