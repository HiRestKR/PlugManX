package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Lifecycle;
import kr.hirest.plugman.paper.check.RegistryInternals;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentLookup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * How a registry was before a write, and the way back. New entries are always the last ids, so they can be taken out
 * again without moving any other entry. Each part of the undo runs even when another one fails. Main thread.
 */
final class RegistryImage<M> {
    private final RegistryInternals in;
    private final MappedRegistry<M> registry;
    private final boolean frozen;
    private final List<Holder.Reference<M>> byId;
    private final Map<?, M> unfrozen;
    private final Lifecycle lifecycle;
    private final DataComponentLookup<M> lookup;
    private final int[] sizes;

    private RegistryImage(RegistryInternals in, MappedRegistry<M> registry) {
        this.in = in;
        this.registry = registry;
        frozen = in.frozen(registry);
        byId = List.copyOf(in.byId(registry));
        unfrozen = Map.copyOf(in.temporaryUnfrozen(registry));
        lifecycle = registry.registryLifecycle();
        lookup = in.componentLookup(registry);
        sizes = sizes();
    }

    static <M> RegistryImage<M> of(RegistryInternals in, MappedRegistry<M> registry) {
        return new RegistryImage<>(in, registry);
    }

    /**
     * Takes the entries out again; they must be absent from this image.
     *
     * @return what is still different from the image, empty when the registry is as it was
     */
    List<String> restore(List<RecordedEntry<M>> added) {
        return restore(added, ApiValues.NONE);
    }

    /** Same, and also drops what the API made of the entries meanwhile. */
    List<String> restore(List<RecordedEntry<M>> added, ApiValues api) {
        var problems = new ArrayList<String>();
        part(problems, () -> truncate(in.byId(registry), byId.size()));
        for (var entry : added.reversed()) {
            part(problems, () -> in.toId(registry).remove(entry.value()));
            part(problems, () -> in.byValue(registry).remove(entry.value()));
            part(problems, () -> in.byKey(registry).remove(entry.key()));
            part(problems, () -> in.byLocation(registry).remove(entry.key().identifier()));
            part(problems, () -> in.registrationInfos(registry).remove(entry.key()));
            part(problems, () -> in.temporaryUnfrozen(registry).remove(entry.key().identifier()));
            part(problems, () -> api.forget(entry.key()));
        }
        part(problems, () -> in.lifecycle(registry, lifecycle));
        part(problems, () -> in.componentLookup(registry, lookup));
        part(problems, () -> in.frozen(registry, frozen));
        part(problems, () -> compare(problems));
        return problems;
    }

    private void compare(List<String> problems) {
        if (!byId.equals(List.copyOf(in.byId(registry)))) problems.add(name("the ids"));
        if (!Arrays.equals(sizes, sizes())) problems.add(name("the lookup tables"));
        if (!unfrozen.equals(in.temporaryUnfrozen(registry))) problems.add(name("the table of open entries"));
        if (registry.registryLifecycle() != lifecycle) problems.add(name("the lifecycle"));
        if (in.componentLookup(registry) != lookup) problems.add(name("the component lookup"));
        if (in.frozen(registry) != frozen) problems.add(name("the frozen flag"));
    }

    private String name(String part) {
        return registry.key().identifier() + ": " + part;
    }

    private int[] sizes() {
        return new int[]{in.toId(registry).size(), in.byValue(registry).size(), in.byKey(registry).size(),
            in.byLocation(registry).size(), in.registrationInfos(registry).size()};
    }

    private void part(List<String> problems, Runnable part) {
        try {
            part.run();
        } catch (RuntimeException | Error e) {
            problems.add(registry.key().identifier() + ": " + e);
        }
    }

    private static void truncate(List<?> list, int size) {
        while (list.size() > size) list.removeLast();
    }
}
