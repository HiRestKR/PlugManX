package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Codec;
import net.minecraft.core.MappedRegistry;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Everything one plugin asked to register in one registry.
 *
 * @param codec the codec of the data files of this registry; absent for a registry that has none
 */
record Recording<M>(MappedRegistry<M> registry, Optional<Codec<M>> codec, List<RecordedEntry<M>> entries) {
    Recording {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(codec, "codec");
        entries = List.copyOf(entries);
    }

    /** The same recording with the given entries only. */
    Recording<M> with(List<RecordedEntry<M>> chosen) {
        return new Recording<>(registry, codec, chosen);
    }
}
