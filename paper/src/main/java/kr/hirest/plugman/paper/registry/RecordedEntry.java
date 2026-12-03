package kr.hirest.plugman.paper.registry;

import net.minecraft.resources.ResourceKey;

import java.util.Objects;

/**
 * One entry that a plugin asked to register, without anything being written.
 *
 * @param value   the built value, {@code null} when building it failed
 * @param problem why there is no value, otherwise {@code null}
 */
record RecordedEntry<M>(ResourceKey<M> key, M value, Exception problem) {
    RecordedEntry {
        Objects.requireNonNull(key, "key");
        if ((value == null) == (problem == null)) throw new IllegalArgumentException(key + " needs either a value or a problem");
    }

    /** {@code <registry> <key>}; a namespace {@code minecraft} of the registry is left out. */
    String label() {
        var registry = key.registry();
        return (registry.getNamespace().equals("minecraft") ? registry.getPath() : registry.toString()) + " " + key.identifier();
    }
}
