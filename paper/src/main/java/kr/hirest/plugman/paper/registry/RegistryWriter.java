package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Lifecycle;
import kr.hirest.plugman.paper.check.RegistryInternals;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.component.DataComponentLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.ResourceKey;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The ten steps of 06 A23 that put finished values into a frozen registry. Runs no plugin code. All groups are written or
 * none: whatever is thrown at any step, every registry touched is put back before the throwable goes on. {@code freeze()}
 * of the server cannot be used, it refuses a registry that has tags. Main thread, nobody connected.
 */
final class RegistryWriter {
    /** The steps in order; REGISTER to UNFROZEN_ENTRY run once per entry. */
    enum At { OPEN, REGISTER, HOLDER, VALUE, TAGS, COMPONENTS, UNFROZEN_ENTRY, CLOSE, OLD_LOOKUP, NEW_LOOKUP, VERIFY }

    /** Called after each step; tests throw here. */
    interface StepHook {
        void after(At step);
    }

    /** The write failed and was undone; the cause is what was thrown. */
    static final class WriteFailed extends Exception {
        private final transient List<String> residues;

        private WriteFailed(Throwable cause, List<String> residues) {
            super(String.valueOf(cause), cause);
            this.residues = residues;
        }

        /** What the undo could not put back; empty is the rule. */
        List<String> residues() {
            return residues;
        }
    }

    /** As the server marks entries of plugins. */
    private static final RegistrationInfo FROM_PLUGIN = new RegistrationInfo(Optional.empty(), Lifecycle.experimental());

    private record Undo<M>(RegistryImage<M> image, List<RecordedEntry<M>> entries) {
        List<String> run(ApiValues api) {
            return image.restore(entries, api);
        }
    }

    private final RegistryInternals in;
    private final ApiValues api;
    private final StepHook hook;

    RegistryWriter(RegistryInternals in, ApiValues api) {
        this(in, api, step -> {
        });
    }

    RegistryWriter(RegistryInternals in, ApiValues api, StepHook hook) {
        this.api = Objects.requireNonNull(api, "api");
        this.in = Objects.requireNonNull(in, "in");
        this.hook = Objects.requireNonNull(hook, "hook");
    }

    /**
     * The caller has made sure that every registry is frozen and holds none of the keys and values.
     *
     * @throws WriteFailed after everything was put back
     */
    void write(List<Recording<?>> groups) throws WriteFailed {
        Deque<Undo<?>> undo = new ArrayDeque<>();
        try {
            for (var group : groups) write(group, undo);
        } catch (Throwable thrown) {
            var residues = new ArrayList<String>();
            for (var step : undo) residues.addAll(step.run(api));
            throw new WriteFailed(thrown, List.copyOf(residues));
        }
    }

    private <M> void write(Recording<M> group, Deque<Undo<?>> undo) {
        var registry = group.registry();
        undo.push(new Undo<>(RegistryImage.of(in, registry), group.entries()));
        in.frozen(registry, false);
        hook.after(At.OPEN);
        for (var entry : group.entries()) write(registry, entry.key(), entry.value());
        in.frozen(registry, true);
        hook.after(At.CLOSE);
        in.componentLookup(registry).findAll(DataComponents.MAX_DAMAGE);
        hook.after(At.OLD_LOOKUP);
        in.componentLookup(registry, new DataComponentLookup<>(in.byId(registry)));
        registry.componentLookup().findAll(DataComponents.MAX_DAMAGE);
        hook.after(At.NEW_LOOKUP);
        for (var entry : group.entries()) verify(registry, entry.key(), entry.value());
        hook.after(At.VERIFY);
    }

    private <M> void write(MappedRegistry<M> registry, ResourceKey<M> key, M value) {
        registry.register(key, value, FROM_PLUGIN);
        hook.after(At.REGISTER);
        Holder.Reference<M> holder = registry.get(key).orElseThrow();
        if (in.temporaryUnfrozen(registry).get(key.identifier()) != value) throw new IllegalStateException(key + " is not in the table of open entries");
        hook.after(At.HOLDER);
        in.bindValue(holder, value);
        hook.after(At.VALUE);
        in.bindTags(holder, List.of());
        hook.after(At.TAGS);
        holder.bindComponents(DataComponentMap.EMPTY);
        hook.after(At.COMPONENTS);
        in.temporaryUnfrozen(registry).remove(key.identifier());
        hook.after(At.UNFROZEN_ENTRY);
    }

    private <M> void verify(MappedRegistry<M> registry, ResourceKey<M> key, M value) {
        var holder = registry.get(key).orElseThrow();
        var ok = in.frozen(registry) && holder.isBound() && holder.areComponentsBound() && holder.tags().findAny().isEmpty()
            && registry.getValue(key) == value && registry.getValue(key.identifier()) == value
            && registry.byId(registry.getId(value)) == value && registry.wrapAsHolder(value) == holder
            && !in.temporaryUnfrozen(registry).containsKey(key.identifier());
        if (!ok) throw new IllegalStateException(key + " cannot be looked up after the write");
    }
}
