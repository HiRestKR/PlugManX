package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Compares registry values by their encoded form (06 A21): two values with the same content are often not equal as
 * objects, because tag sets inside them compare by identity. Main thread.
 */
final class EncodedValues {
    private final Supplier<? extends DynamicOps<Tag>> ops;

    EncodedValues(Supplier<? extends DynamicOps<Tag>> ops) {
        this.ops = Objects.requireNonNull(ops, "ops");
    }

    static EncodedValues live() {
        return new EncodedValues(() -> MinecraftServer.getServer().registryAccess().createSerializationContext(NbtOps.INSTANCE));
    }

    /**
     * True only when both values can be encoded and the encoded forms are equal. A registry without a codec has plain
     * values that hold no tag sets; they are compared as objects.
     */
    <M> boolean same(Optional<Codec<M>> codec, M a, M b) {
        if (codec.isEmpty()) return a.equals(b);
        try {
            var first = codec.get().encodeStart(ops.get(), a).result();
            return first.isPresent() && first.equals(codec.get().encodeStart(ops.get(), b).result());
        } catch (RuntimeException notEncodable) {
            return false;
        }
    }

    /**
     * Why a client could not be sent this value: it cannot be encoded, or the encoded form cannot be read back. One such
     * entry in a registry stops every login.
     */
    <M> Optional<String> unsendable(Optional<Codec<M>> codec, M value) {
        if (codec.isEmpty()) return Optional.of("the registry has no codec");
        try {
            var encoded = codec.get().encodeStart(ops.get(), value);
            if (encoded.error().isPresent()) return Optional.of(encoded.error().get().message());
            return codec.get().parse(ops.get(), encoded.getOrThrow()).error().map(error -> error.message());
        } catch (RuntimeException e) {
            return Optional.of(e.toString());
        }
    }
}
