package kr.hirest.plugman.paper.registry;

import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.lifecycle.event.registrar.ReloadableRegistrarEvent;
import io.papermc.paper.registry.data.util.Conversions;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;

import java.util.List;

/**
 * The real registries of the dev bundle without a server: the static ones, and the data-driven ones read from the
 * vanilla data pack, frozen and with their tags. Made once per test JVM.
 */
public final class VanillaServer {
    private static VanillaServer instance;

    private final RegistryAccess.Frozen access;
    private final Conversions conversions;

    private VanillaServer() {
        SharedConstants.tryDetectVersion();
        LaunchEntryPointHandler.enterBootstrappers();
        Bootstrap.bootStrap();
        var packs = ServerPacksSource.createVanillaTrustedRepository();
        packs.reload();
        packs.setSelected(List.of("vanilla"), false);
        try (var files = new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected())) {
            LayeredRegistryAccess<RegistryLayer> layers = RegistryLayer.createRegistryAccess();
            var cause = ReloadableRegistrarEvent.Cause.INITIAL;
            List<Registry.PendingTags<?>> tags = TagLoader.loadTagsForExistingRegistries(files, layers.getLayer(RegistryLayer.STATIC), cause);
            List<HolderLookup.RegistryLookup<?>> context = TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.WORLD), tags);
            var world = RegistryDataLoader.load(files, context, RegistryDataLoader.WORLD_REGISTRIES, Runnable::run, cause).join();
            tags.forEach(Registry.PendingTags::apply);
            access = layers.replaceFrom(RegistryLayer.WORLD, world).compositeAccess();
            BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(access).forEach(DataComponentInitializers.PendingComponents::apply);
        }
        conversions = new Conversions(new RegistryOps.HolderLookupAdapter(access));
    }

    public static synchronized VanillaServer get() {
        if (instance == null) instance = new VanillaServer();
        return instance;
    }

    public RegistryAccess.Frozen access() {
        return access;
    }

    Conversions conversions() {
        return conversions;
    }
}
