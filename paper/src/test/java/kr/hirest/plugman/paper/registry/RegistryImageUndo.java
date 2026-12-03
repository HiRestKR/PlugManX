package kr.hirest.plugman.paper.registry;

import kr.hirest.plugman.paper.check.Internals;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Takes the entries of a test out of the shared registry again. */
final class RegistryImageUndo {
    private final MappedRegistry<DamageType> registry;
    private final RegistryImage<DamageType> image;

    RegistryImageUndo(MappedRegistry<DamageType> registry) {
        this.registry = registry;
        image = RegistryImage.of(Internals.resolve().registries(), registry);
    }

    ResourceKey<DamageType> key(String key) {
        return ResourceKey.create(Registries.DAMAGE_TYPE, Identifier.parse(key));
    }

    void run(String... keys) {
        var added = new ArrayList<RecordedEntry<DamageType>>();
        for (var key : keys) {
            var value = registry.getValue(key(key));
            if (value != null) added.add(new RecordedEntry<>(key(key), value, null));
        }
        assertEquals(List.of(), image.restore(added, ApiValues.live(Internals.resolve().registries())));
    }
}
