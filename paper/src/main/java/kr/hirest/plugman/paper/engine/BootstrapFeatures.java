package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEventType;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.event.type.RegistryEntryAddEventTypeImpl;
import io.papermc.paper.registry.event.type.RegistryLifecycleEventType;
import io.papermc.paper.tag.PaperTagListenerManager;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Load step 4, the exact feature check: what a bootstrapper really registered, seen by its handlers. Tags and data
 * packs without {@code --data} are not applied. Registry handlers go to the {@link RegistryGate}. Runs before the plugin
 * is constructed. Main thread.
 */
final class BootstrapFeatures {
    private final Function<BootstrapContext, List<? extends LifecycleEventType<?, ?, ?>>> types;
    private final Optional<RegistryGate> registries;

    /**
     * @param types      the event types for which this owner has a handler
     * @param registries absent: registry entries are reported as not applied, nothing is written
     */
    BootstrapFeatures(Function<BootstrapContext, List<? extends LifecycleEventType<?, ?, ?>>> types, Optional<RegistryGate> registries) {
        this.types = Objects.requireNonNull(types, "types");
        this.registries = Objects.requireNonNull(registries, "registries");
    }

    static BootstrapFeatures live(LifecycleHandlers handlers, Optional<RegistryGate> registries) {
        return new BootstrapFeatures(context -> handlers.ownedBy(owner -> owner == context).stream().map(LifecycleHandlers.Handler::type).toList(), registries);
    }

    List<FeatureFinding> check(BootstrapContext context, PluginId id, OpOptions options) throws LoadRefused {
        Map<Feature, Set<String>> found = new EnumMap<>(Feature.class);
        for (var type : types.apply(context)) {
            feature(type).ifPresent(feature -> found.computeIfAbsent(feature, key -> new LinkedHashSet<>()).add(type.name()));
        }
        var out = new ArrayList<FeatureFinding>();
        if (!options.data()) {
            add(out, found, Feature.TAGS, id, Support.NEEDS_DATA);
            add(out, found, Feature.DATAPACK, id, Support.NEEDS_DATA);
        }
        if (registries.isEmpty()) {
            add(out, found, Feature.REGISTRY, id, Support.FORCE_ONLY);
            add(out, found, Feature.REGISTRY_MODIFY, id, Support.REFUSED);
        } else if (found.containsKey(Feature.REGISTRY) || found.containsKey(Feature.REGISTRY_MODIFY)) {
            out.addAll(registries.get().check(context, id, options));
        }
        return out;
    }

    private static void add(List<FeatureFinding> out, Map<Feature, Set<String>> found, Feature feature, PluginId id, Support support) {
        var names = found.get(feature);
        if (names != null) out.add(new FeatureFinding(id, feature, support, String.join(", ", names)));
    }

    private static Optional<Feature> feature(LifecycleEventType<?, ?, ?> type) {
        if (type instanceof RegistryEntryAddEventTypeImpl<?, ?>) return Optional.of(Feature.REGISTRY_MODIFY);
        if (type instanceof RegistryLifecycleEventType<?, ?>) return Optional.of(Feature.REGISTRY);
        var name = type.name();
        if (name.equals(LifecycleEvents.DATAPACK_DISCOVERY.name())) return Optional.of(Feature.DATAPACK);
        var tags = name.equals(PaperTagListenerManager.PRE_FLATTEN_EVENT_NAME) || name.equals(PaperTagListenerManager.POST_FLATTEN_EVENT_NAME);
        return tags ? Optional.of(Feature.TAGS) : Optional.empty();
    }
}
