package kr.hirest.plugman.paper.registry;

import io.papermc.paper.registry.PaperRegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.RegistryInternals;
import kr.hirest.plugman.paper.registry.RegistryWriter.At;
import kr.hirest.plugman.paper.registry.RegistryWriter.WriteFailed;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import org.bukkit.NamespacedKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ten steps and their undo on the real, frozen, tagged registries of the dev bundle. */
class RegistryWriterTest {
    private final RegistryInternals in = Internals.resolve().registries();
    private final MappedRegistry<Enchantment> enchantments = registry(Registries.ENCHANTMENT);
    private final MappedRegistry<DamageType> damage = registry(Registries.DAMAGE_TYPE);
    private final List<Runnable> undo = new ArrayList<>();

    @AfterEach
    void takeOut() {
        undo.reversed().forEach(Runnable::run);
    }

    static <M> MappedRegistry<M> registry(ResourceKey<? extends Registry<M>> key) {
        return (MappedRegistry<M>) VanillaServer.get().access().lookupOrThrow(key);
    }

    static <M> ResourceKey<M> key(ResourceKey<? extends Registry<M>> registry, String path) {
        return ResourceKey.create(registry, Identifier.fromNamespaceAndPath("tptest", path));
    }

    private RecordedEntry<Enchantment> enchantment(String path) {
        var sharpness = enchantments.getValueOrThrow(Enchantments.SHARPNESS);
        var copy = new Enchantment(sharpness.description(), sharpness.definition(), sharpness.exclusiveSet(), sharpness.effects());
        return new RecordedEntry<>(key(Registries.ENCHANTMENT, path), copy, null);
    }

    static RecordedEntry<DamageType> damage(String path) {
        return new RecordedEntry<>(key(Registries.DAMAGE_TYPE, path), new DamageType(path, 0.5F), null);
    }

    static <M> Recording<M> group(MappedRegistry<M> registry, List<RecordedEntry<M>> entries) {
        return new Recording<>(registry, ServerRegistries.codec(registry.key()), entries);
    }

    /** Everything a registry holds, in a form that compares objects by identity. */
    private <M> Map<String, Object> dump(MappedRegistry<M> r) {
        var out = new LinkedHashMap<String, Object>();
        out.put("frozen", in.frozen(r));
        out.put("unfrozen", Map.copyOf(in.temporaryUnfrozen(r)));
        out.put("byId", List.copyOf(in.byId(r)).stream().map(System::identityHashCode).toList());
        out.put("toId", byIdentity(in.toId(r)));
        out.put("byValue", byIdentity(in.byValue(r)));
        out.put("byKey", Map.copyOf(in.byKey(r)));
        out.put("byLocation", Map.copyOf(in.byLocation(r)));
        out.put("infos", byIdentity(in.registrationInfos(r)));
        out.put("lifecycle", r.registryLifecycle());
        out.put("lookup", System.identityHashCode(in.componentLookup(r)));
        var tags = new LinkedHashMap<String, Object>();
        r.getTags().forEach(tag -> tags.put(tag.key().location().toString(), tag.stream().toList()));
        out.put("tags", tags);
        var holders = new IdentityHashMap<Object, Object>();
        r.listElements().forEach(h -> holders.put(h, List.of(System.identityHashCode(h.value()), h.components(), h.tags().map(t -> t.location().toString()).sorted().toList())));
        out.put("holders", byIdentity(holders));
        return out;
    }

    private static Map<Integer, Object> byIdentity(Map<?, ?> map) {
        var out = new TreeMap<Integer, Object>();
        map.forEach((key, value) -> out.put(System.identityHashCode(key), value));
        return out;
    }

    private void write(RegistryWriter writer, Recording<?>... groups) throws WriteFailed {
        for (var group : groups) remember(group);
        writer.write(List.of(groups));
    }

    private <M> void remember(Recording<M> group) {
        var image = RegistryImage.of(in, group.registry());
        undo.add(() -> assertEquals(List.of(), image.restore(group.entries())));
    }

    @Test
    void theRegistriesAreTheRealFrozenOnesWithTags() {
        assertTrue(in.complete());
        assertTrue(enchantments.size() > 40 && in.frozen(enchantments));
        assertTrue(enchantments.getTags().count() > 5);
        assertTrue(damage.getTags().count() > 5);
    }

    @Test
    void aWrittenEntryAnswersEveryLookupAndOldOnesKeepTheirIds() throws Exception {
        var before = List.copyOf(in.byId(enchantments));
        var entry = enchantment("a");
        write(new RegistryWriter(in, ApiValues.NONE), group(enchantments, List.of(entry)));
        var holder = enchantments.get(entry.key()).orElseThrow();
        assertEquals(before.size(), enchantments.getId(entry.value()));
        assertEquals(before, List.copyOf(in.byId(enchantments)).subList(0, before.size()));
        assertSame(entry.value(), enchantments.byId(before.size()));
        assertSame(entry.value(), enchantments.getValue(entry.key().identifier()));
        assertSame(holder, enchantments.wrapAsHolder(entry.value()));
        assertEquals(DataComponentMap.EMPTY, holder.components());
        assertTrue(in.frozen(enchantments) && in.temporaryUnfrozen(enchantments).isEmpty());
        enchantments.componentLookup().findAll(DataComponents.MAX_DAMAGE);
        assertThrows(IllegalStateException.class, () -> enchantments.register(key(Registries.ENCHANTMENT, "late"), entry.value(), null), "frozen again");
    }

    @Test
    void aThrowAfterAnyStepOfAnyEntryLeavesBothRegistriesExactlyAsBefore() {
        var groups = new Recording<?>[]{
            group(enchantments, List.of(enchantment("a"), enchantment("b"))), group(damage, List.of(damage("c"), damage("d")))};
        var enchantmentsBefore = dump(enchantments);
        var damageBefore = dump(damage);
        var steps = new ArrayList<At>();
        for (var stop = 1; ; stop++) {
            var count = new int[1];
            var last = stop;
            var writer = new RegistryWriter(in, ApiValues.NONE, at -> {
                if (++count[0] < last) return;
                steps.add(at);
                if (last % 2 == 0) throw new IllegalStateException("at " + at);
                throw new StackOverflowError("at " + at);
            });
            if (stop > 2 * (2 * 6 + 5)) break;
            var failed = assertThrows(WriteFailed.class, () -> writer.write(List.of(groups)), "stop " + stop);
            assertEquals(List.of(), failed.residues());
            assertEquals("at " + steps.getLast(), failed.getCause().getMessage());
            assertEquals(enchantmentsBefore, dump(enchantments), "enchantments after a throw at " + steps.getLast() + ", call " + stop);
            assertEquals(damageBefore, dump(damage), "damage types after a throw at " + steps.getLast() + ", call " + stop);
        }
        assertEquals(34, steps.size());
        for (var at : At.values()) assertTrue(steps.contains(at), at + " was never hit");
        assertEquals(At.VERIFY, steps.getLast());
    }

    @Test
    void theApiObjectsOfTakenOutEntriesAreDroppedAfterTheEntriesAreGone() {
        var forgotten = new ArrayList<ResourceKey<?>>();
        ApiValues api = key -> {
            assertTrue(damage.get(key.identifier()).isEmpty(), "still there, so a reader could bring it back");
            forgotten.add(key);
        };
        var c = damage("c");
        var writer = new RegistryWriter(in, api, at -> {
            if (at == At.CLOSE) throw new IllegalStateException("now");
        });
        assertThrows(WriteFailed.class, () -> writer.write(List.of(group(damage, List.of(c)))));
        assertEquals(List.of(c.key()), forgotten);
    }

    @Test
    void theLiveApiTableForgetsExactlyTheKey() {
        var api = PaperRegistryAccess.instance().getRegistry(RegistryKey.DAMAGE_TYPE);
        var cactus = api.get(NamespacedKey.minecraft("cactus"));
        var lava = api.get(NamespacedKey.minecraft("lava"));
        assertSame(cactus, api.get(NamespacedKey.minecraft("cactus")), "kept");
        ApiValues.live(in).forget(ResourceKey.create(Registries.DAMAGE_TYPE, Identifier.withDefaultNamespace("cactus")));
        assertNotSame(cactus, api.get(NamespacedKey.minecraft("cactus")), "made again");
        assertSame(lava, api.get(NamespacedKey.minecraft("lava")));
    }

    @Test
    void theServersOwnRefusalInTheMiddleIsUndoneToo() {
        var ok = enchantment("a");
        var sameValue = new RecordedEntry<>(key(Registries.ENCHANTMENT, "b"), ok.value(), null);
        var before = dump(enchantments);
        var failed = assertThrows(WriteFailed.class, () -> new RegistryWriter(in, ApiValues.NONE).write(List.of(group(enchantments, List.of(ok, sameValue)))));
        assertTrue(failed.getCause().getMessage().contains("duplicate value"), failed.getCause().getMessage());
        assertEquals(before, dump(enchantments));
    }

    @Test
    void afterAnUndoTheSameEntriesCanBeWritten() throws Exception {
        var group = group(damage, List.of(damage("c"), damage("d")));
        var failing = new RegistryWriter(in, ApiValues.NONE, at -> {
            if (at == At.COMPONENTS) throw new IllegalStateException("now");
        });
        assertThrows(WriteFailed.class, () -> failing.write(List.of(group)));
        var size = damage.size();
        write(new RegistryWriter(in, ApiValues.NONE), group);
        assertEquals(size + 2, damage.size());
        for (var value : damage) assertFalse(value.msgId().isEmpty());
    }

    @Test
    void whatCannotBePutBackIsNamed() {
        var failing = new RegistryWriter(in, ApiValues.NONE, at -> {
            if (at != At.CLOSE) return;
            // Another writer added an entry of its own meanwhile; the undo must not pretend that all is as before.
            in.byLocation(damage).put(Identifier.fromNamespaceAndPath("tptest", "foreign"), damage.getAny().orElseThrow());
            throw new IllegalStateException("now");
        });
        try {
            var failed = assertThrows(WriteFailed.class, () -> failing.write(List.of(group(damage, List.of(damage("c"))))));
            assertEquals(List.of("minecraft:damage_type: the lookup tables"), failed.residues());
        } finally {
            in.byLocation(damage).remove(Identifier.fromNamespaceAndPath("tptest", "foreign"));
        }
    }
}
