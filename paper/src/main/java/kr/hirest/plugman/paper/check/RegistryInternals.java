package kr.hirest.plugman.paper.check;

import com.mojang.serialization.Lifecycle;
import it.unimi.dsi.fastutil.objects.ObjectList;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.component.DataComponentLookup;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.network.ServerConnectionListener;
import net.minecraft.tags.TagKey;

import org.bukkit.NamespacedKey;
import org.bukkit.craftbukkit.CraftRegistry;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.stream.Stream;

/**
 * Private parts of a registry, for the {@code --force} write of a new entry and its undo. The whole group is optional:
 * when one member is absent, registry writes are refused and every other operation is unaffected. Main thread, and only
 * while no player is connected.
 */
public final class RegistryInternals {
    private static final String REGISTRY = "net.minecraft.core.MappedRegistry";
    private static final String REFERENCE = "net.minecraft.core.Holder$Reference";
    private static final String CRAFT = "org.bukkit.craftbukkit.CraftRegistry";
    private static final String CONNECTIONS = "net.minecraft.server.network.ServerConnectionListener";

    private final VarHandle frozen;
    private final VarHandle unfrozen;
    private final VarHandle byId;
    private final VarHandle componentLookup;
    private final VarHandle toId;
    private final VarHandle byValue;
    private final VarHandle byKey;
    private final VarHandle byLocation;
    private final VarHandle registrationInfos;
    private final VarHandle registryLifecycle;
    private final VarHandle apiCache;
    private final VarHandle pending;
    private final MethodHandle bindValue;
    private final MethodHandle bindTags;

    RegistryInternals(Handles h) {
        frozen = h.field(REGISTRY, "frozen", false);
        unfrozen = h.field(REGISTRY, "temporaryUnfrozenMap", false);
        byId = h.field(REGISTRY, "byId", false);
        componentLookup = h.field(REGISTRY, "componentLookup", false);
        toId = h.field(REGISTRY, "toId", false);
        byValue = h.field(REGISTRY, "byValue", false);
        byKey = h.field(REGISTRY, "byKey", false);
        byLocation = h.field(REGISTRY, "byLocation", false);
        registrationInfos = h.field(REGISTRY, "registrationInfos", false);
        registryLifecycle = h.field(REGISTRY, "registryLifecycle", false);
        apiCache = h.field(CRAFT, "cache", false);
        pending = h.field(CONNECTIONS, "pendingConnections", false);
        bindValue = h.method(REFERENCE, "bindValue", false, Object.class);
        bindTags = h.method(REFERENCE, "bindTags", false, Collection.class);
    }

    /** True when this server has every member of the group, so a registry write can also be undone. */
    public boolean complete() {
        return Stream.of(frozen, unfrozen, byId, componentLookup, toId, byValue, byKey, byLocation, registrationInfos,
            registryLifecycle, pending, bindValue, bindTags).allMatch(Objects::nonNull);
    }

    public boolean frozen(MappedRegistry<?> registry) {
        return (boolean) Handles.need(frozen, REGISTRY + "#frozen").get(registry);
    }

    public void frozen(MappedRegistry<?> registry, boolean value) {
        Handles.need(frozen, REGISTRY + "#frozen").set(registry, value);
    }

    /** Entries written while the registry is open, by identifier; the registry reads them back until it is frozen. */
    @SuppressWarnings("unchecked")
    public <T> Map<?, T> temporaryUnfrozen(MappedRegistry<T> registry) {
        return (Map<?, T>) Handles.need(unfrozen, REGISTRY + "#temporaryUnfrozenMap").get(registry);
    }

    /** The holders in id order; the last one is the newest entry. */
    @SuppressWarnings("unchecked")
    public <T> ObjectList<Holder.Reference<T>> byId(MappedRegistry<T> registry) {
        return (ObjectList<Holder.Reference<T>>) Handles.need(byId, REGISTRY + "#byId").get(registry);
    }

    /** The id of every value, live; keys are compared by identity. */
    @SuppressWarnings("unchecked")
    public <T> Map<T, Integer> toId(MappedRegistry<T> registry) {
        return (Map<T, Integer>) Handles.need(toId, REGISTRY + "#toId").get(registry);
    }

    /** The holder of every value, live; keys are compared by identity. */
    @SuppressWarnings("unchecked")
    public <T> Map<T, Holder.Reference<T>> byValue(MappedRegistry<T> registry) {
        return (Map<T, Holder.Reference<T>>) Handles.need(byValue, REGISTRY + "#byValue").get(registry);
    }

    /** The holder of every key, live. */
    @SuppressWarnings("unchecked")
    public <T> Map<ResourceKey<T>, Holder.Reference<T>> byKey(MappedRegistry<T> registry) {
        return (Map<ResourceKey<T>, Holder.Reference<T>>) Handles.need(byKey, REGISTRY + "#byKey").get(registry);
    }

    /** The holder of every identifier, live. */
    @SuppressWarnings("unchecked")
    public <T> Map<Identifier, Holder.Reference<T>> byLocation(MappedRegistry<T> registry) {
        return (Map<Identifier, Holder.Reference<T>>) Handles.need(byLocation, REGISTRY + "#byLocation").get(registry);
    }

    /** Where every entry came from, live; keys are compared by identity. */
    @SuppressWarnings("unchecked")
    public <T> Map<ResourceKey<T>, RegistrationInfo> registrationInfos(MappedRegistry<T> registry) {
        return (Map<ResourceKey<T>, RegistrationInfo>) Handles.need(registrationInfos, REGISTRY + "#registrationInfos").get(registry);
    }

    /** Sets the lifecycle of the whole registry back; each registration adds its own to it. */
    public void lifecycle(MappedRegistry<?> registry, Lifecycle value) {
        Handles.need(registryLifecycle, REGISTRY + "#registryLifecycle").set(registry, value);
    }

    /** The component lookup object, or {@code null} before the first freeze. */
    @SuppressWarnings("unchecked")
    public <T> DataComponentLookup<T> componentLookup(MappedRegistry<T> registry) {
        return (DataComponentLookup<T>) Handles.need(componentLookup, REGISTRY + "#componentLookup").get(registry);
    }

    public <T> void componentLookup(MappedRegistry<T> registry, DataComponentLookup<T> lookup) {
        Handles.need(componentLookup, REGISTRY + "#componentLookup").set(registry, lookup);
    }

    public <T> void bindValue(Holder.Reference<T> holder, T value) {
        try {
            Handles.need(bindValue, REFERENCE + "#bindValue").invoke(holder, value);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    public <T> void bindTags(Holder.Reference<T> holder, Collection<TagKey<T>> tags) {
        try {
            Handles.need(bindTags, REFERENCE + "#bindTags").invoke(holder, tags);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    /** Drops the API object of a key that was taken out again. Does nothing when this server keeps no such table. */
    public void forgetApiValue(CraftRegistry<?, ?> registry, NamespacedKey key) {
        if (apiCache != null) ((Map<?, ?>) apiCache.get(registry)).remove(key);
    }

    /** Connections that are still logging in; part of the check that nobody can join during a write. */
    public Queue<?> pendingConnections(ServerConnectionListener listener) {
        return (Queue<?>) Handles.need(pending, CONNECTIONS + "#pendingConnections").get(listener);
    }
}
