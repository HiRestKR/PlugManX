package kr.hirest.plugman.paper.registry;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.AbstractLifecycleEventHandlerConfiguration;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.DamageTypeRegistryEntry;
import io.papermc.paper.registry.event.RegistryComposeEvent;
import io.papermc.paper.registry.event.RegistryEvents;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;
import net.kyori.adventure.key.Key;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import org.bukkit.damage.DamageType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A forced load that went through, and what later loads of the plugin find. */
class ForcedThenCheckTest {
    private static final PluginId ID = new PluginId("Target");
    private static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);
    private static final OpOptions FORCE = new OpOptions(false, true, DependentsMode.LINKED);

    private final VanillaServer server = VanillaServer.get();
    private final MappedRegistry<net.minecraft.world.damagesource.DamageType> damage = RegistryWriterTest.registry(Registries.DAMAGE_TYPE);
    private final RegistryImageUndo undo = new RegistryImageUndo(damage);
    private final LifecycleHandlers handlers = new LifecycleHandlers(Internals.resolve().plugins());
    private final boolean flagBefore = Internals.resolve().plugins().blockPluginReloading();
    private final RegistryCheck check;

    ForcedThenCheckTest() {
        var in = Internals.resolve().registries();
        var values = new EncodedValues(() -> server.access().createSerializationContext(NbtOps.INSTANCE));
        check = new RegistryCheck(new ServerRegistries(handlers, server::access, server::conversions), values,
            new ForcedRegistration(in, new RegistryWriter(in, ApiValues.live(in)), values, () -> new Connections(0, 0, 0), new LoginHold(),
                new ReentrantLock(), millis -> {
                }, DataProblem::english));
    }

    @AfterEach
    void takeOut() {
        undo.run("tptest:a", "tptest:b");
        Internals.resolve().plugins().blockPluginReloading(flagBefore);
    }

    /** Each load is a new bootstrap context that registers these keys with their exhaustion. */
    private List<FeatureFinding> load(OpOptions options, Map<String, Float> entries) throws RegistryRefusedException {
        var context = Contexts.of("Target");
        var type = (AbstractLifecycleEventType<BootstrapContext, RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder>, ?>) RegistryEvents.DAMAGE_TYPE.compose();
        var handler = (AbstractLifecycleEventHandlerConfiguration<BootstrapContext, RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder>>)
            type.newHandler(event -> entries.forEach((key, exhaustion) -> event.registry().registerWith(name(key),
                factory -> factory.copyFrom(name("minecraft:lava")).exhaustion(exhaustion))));
        handler.registerFrom(context);
        try {
            return check.check(context, ID, options);
        } finally {
            type.removeMatching(h -> h.owner() == context);
        }
    }

    private static TypedKey<DamageType> name(String key) {
        return TypedKey.create(RegistryKey.DAMAGE_TYPE, Key.key(key));
    }

    private static Map<String, Float> entries(Object... pairs) {
        var out = new LinkedHashMap<String, Float>();
        for (var i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], (Float) pairs[i + 1]);
        return out;
    }

    private static FeatureFinding forced(String keys) {
        return new FeatureFinding(ID, Feature.REGISTRY, Support.FORCE_ONLY, DataProblem.FORCED.english(List.of(keys)));
    }

    @Test
    void theEntriesOfAForcedLoadAreFoundByEveryLaterLoad() throws Exception {
        assertEquals(List.of(forced("damage_type tptest:a")), load(FORCE, entries("tptest:a", 3F)));
        var value = damage.getValue(undo.key("tptest:a"));
        assertEquals(List.of(), load(PLAIN, entries("tptest:a", 3F)), "unchanged, no force needed any more");
        assertEquals(List.of(), load(FORCE, entries("tptest:a", 3F)));
        assertEquals(List.of(new FeatureFinding(ID, Feature.REGISTRY, Support.WORKS, "damage_type tptest:a")), load(FORCE, entries("tptest:a", 4F)), "never changed");
        assertSame(value, damage.getValue(undo.key("tptest:a")));
    }

    @Test
    void aSecondForcedLoadRegistersOnlyWhatIsNew() throws Exception {
        load(FORCE, entries("tptest:a", 3F));
        var first = damage.getValue(undo.key("tptest:a"));
        var size = damage.size();
        assertEquals(Kind.MISSING_KEYS, assertThrows(RegistryRefusedException.class, () -> load(PLAIN, entries("tptest:a", 3F, "tptest:b", 5F))).kind());
        assertEquals(List.of(forced("damage_type tptest:b")), load(FORCE, entries("tptest:a", 3F, "tptest:b", 5F)));
        assertEquals(size + 1, damage.size());
        assertSame(first, damage.getValue(undo.key("tptest:a")));
        assertEquals(5F, damage.getValue(undo.key("tptest:b")).exhaustion());
        assertEquals(size, damage.getId(damage.getValue(undo.key("tptest:b"))));
        assertEquals(List.of(), load(PLAIN, entries("tptest:b", 5F)));
    }
}
