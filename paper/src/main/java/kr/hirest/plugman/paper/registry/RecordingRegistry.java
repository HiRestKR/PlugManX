package kr.hirest.plugman.paper.registry;

import io.papermc.paper.registry.PaperRegistries;
import io.papermc.paper.registry.PaperRegistryBuilder;
import io.papermc.paper.registry.PaperRegistryBuilderFactory;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.util.Conversions;
import io.papermc.paper.registry.event.WritableRegistry;
import net.minecraft.core.MappedRegistry;
import net.minecraft.resources.ResourceKey;
import org.bukkit.Keyed;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * What a compose handler gets instead of the server's registry: it builds the values with the server's own builders and
 * remembers them, and writes nothing. A value that cannot be built is remembered with its problem, so the list of keys
 * stays complete. Closed after the handler ran; a later call by the plugin throws. Main thread.
 */
final class RecordingRegistry<M, A extends Keyed, B extends PaperRegistryBuilder<M, A>> implements WritableRegistry<A, B> {
    private final MappedRegistry<M> registry;
    private final PaperRegistryBuilder.Filler<M, A, B> filler;
    private final Conversions conversions;
    private final List<RecordedEntry<M>> entries = new ArrayList<>();
    private boolean closed;

    RecordingRegistry(MappedRegistry<M> registry, PaperRegistryBuilder.Filler<M, A, B> filler, Conversions conversions) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.filler = Objects.requireNonNull(filler, "filler");
        this.conversions = Objects.requireNonNull(conversions, "conversions");
    }

    @Override
    public void registerWith(TypedKey<A> key, Consumer<RegistryBuilderFactory<A, B>> value) {
        if (closed) throw new IllegalStateException("the registry event is over, cannot register " + key);
        ResourceKey<M> name = PaperRegistries.toNms(key);
        entries.add(record(name, value));
    }

    private RecordedEntry<M> record(ResourceKey<M> name, Consumer<RegistryBuilderFactory<A, B>> value) {
        var factory = new PaperRegistryBuilderFactory<>(registry.key(), conversions, filler, this::existing);
        try {
            value.accept(factory);
            var built = Objects.requireNonNull(factory.requireBuilder().build(), "the builder gave no value");
            return new RecordedEntry<>(name, built, null);
        } catch (Exception e) {
            return new RecordedEntry<>(name, null, e);
        }
    }

    /** For {@code copyFrom}: an entry of the same event first, as at server start, then the live registry. */
    private Optional<M> existing(ResourceKey<M> key) {
        for (var entry : entries) if (entry.key() == key && entry.value() != null) return Optional.of(entry.value());
        return registry.getOptional(key);
    }

    void close() {
        closed = true;
    }

    List<RecordedEntry<M>> entries() {
        return List.copyOf(entries);
    }
}
