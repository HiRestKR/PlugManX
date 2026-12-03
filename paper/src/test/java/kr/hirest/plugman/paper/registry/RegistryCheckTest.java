package kr.hirest.plugman.paper.registry;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Lifecycle;
import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEvent;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.AbstractLifecycleEventHandlerConfiguration;
import io.papermc.paper.plugin.lifecycle.event.types.AbstractLifecycleEventType;
import io.papermc.paper.registry.PaperRegistryListenerManager;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.DamageTypeRegistryEntry;
import io.papermc.paper.registry.data.GameEventRegistryEntry;
import io.papermc.paper.registry.event.RegistryComposeEvent;
import io.papermc.paper.registry.event.RegistryEntryAddEvent;
import io.papermc.paper.registry.event.RegistryEvents;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;
import net.kyori.adventure.key.Key;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import org.bukkit.GameEvent;
import org.bukkit.damage.DamageType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real compose events, builders, codecs and registries; only the server around them is missing. */
class RegistryCheckTest {
    private static final PluginId ID = new PluginId("Target");
    private static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);
    private static final OpOptions FORCE = new OpOptions(false, true, DependentsMode.LINKED);

    private final VanillaServer server = VanillaServer.get();
    private final LifecycleHandlers handlers = new LifecycleHandlers(Internals.resolve().plugins());
    private final boolean flagBefore = Internals.resolve().plugins().blockPluginReloading();
    private final BootstrapContext own = Contexts.of("Target");
    private final BootstrapContext other = Contexts.of("Target");
    private final Connections connections = new Connections(0, 0, 0);

    @AfterEach
    void takeOutHandlers() {
        for (var handler : handlers.ownedBy(owner -> owner == own || owner == other)) handler.type().removeMatching(h -> h.owner() == own || h.owner() == other);
        Internals.resolve().plugins().blockPluginReloading(flagBefore);
    }

    private RegistryCheck check() {
        var in = Internals.resolve().registries();
        var values = new EncodedValues(() -> server.access().createSerializationContext(NbtOps.INSTANCE));
        // Stops after the first step, so the shared registries of the test JVM stay as they are.
        var writer = new RegistryWriter(in, ApiValues.NONE, at -> {
            throw new IllegalStateException("reached the write");
        });
        return new RegistryCheck(new ServerRegistries(handlers, server::access, server::conversions), values,
            new ForcedRegistration(in, writer, values, () -> connections, new LoginHold(), new ReentrantLock(), millis -> {
            }, DataProblem::english));
    }

    private static TypedKey<DamageType> key(String key) {
        return TypedKey.create(RegistryKey.DAMAGE_TYPE, Key.key(key));
    }

    private void compose(BootstrapContext owner, Consumer<RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder>> handler) {
        var type = (AbstractLifecycleEventType<BootstrapContext, RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder>, ?>) RegistryEvents.DAMAGE_TYPE.compose();
        register(type, owner, handler);
    }

    private static <E extends LifecycleEvent> void register(AbstractLifecycleEventType<BootstrapContext, E, ?> type, BootstrapContext owner, Consumer<E> handler) {
        var configuration = (AbstractLifecycleEventHandlerConfiguration<BootstrapContext, E>) type.newHandler(handler::accept);
        configuration.registerFrom(owner);
    }

    private static void copyLava(RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder> event, String name) {
        event.registry().registerWith(key(name), factory -> factory.copyFrom(key("minecraft:lava")));
    }

    @Test
    void anEntryWithTheSameEncodedValueIsFine() throws Exception {
        compose(own, event -> event.registry().registerWith(key("minecraft:lava"), factory -> factory.copyFrom(key("minecraft:lava"))));
        assertEquals(List.of(), check().check(own, ID, PLAIN));
    }

    @Test
    void aDifferentValueIsReportedAsNotApplied() throws Exception {
        compose(own, event -> event.registry().registerWith(key("minecraft:lava"), factory -> factory.copyFrom(key("minecraft:lava")).exhaustion(9F)));
        assertEquals(List.of(new FeatureFinding(ID, Feature.REGISTRY, Support.WORKS, "damage_type minecraft:lava")), check().check(own, ID, PLAIN));
    }

    @Test
    void missingKeysRefuseWithTheWholeListAndNothingIsWritten() {
        var size = server.access().lookupOrThrow(Registries.DAMAGE_TYPE).listElements().count();
        compose(own, event -> {
            copyLava(event, "tptest:a");
            event.registry().registerWith(key("tptest:broken"), factory -> factory.copyFrom(key("tptest:unknown")));
            copyLava(event, "minecraft:lava");
            copyLava(event, "tptest:b");
        });
        var refused = assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, PLAIN));
        assertEquals(Kind.MISSING_KEYS, refused.kind());
        assertEquals(List.of("damage_type tptest:a", "damage_type tptest:broken", "damage_type tptest:b"), refused.keys());
        assertEquals("registry entries do not exist: damage_type tptest:a, damage_type tptest:broken, damage_type tptest:b", refused.text(DataProblem::english));
        assertEquals(size, server.access().lookupOrThrow(Registries.DAMAGE_TYPE).listElements().count());
    }

    @Test
    void withForceOnlyTheMissingEntriesGoToTheWrite() {
        compose(own, event -> {
            copyLava(event, "minecraft:lava");
            copyLava(event, "tptest:a");
        });
        var refused = assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, FORCE));
        assertEquals(Kind.WRITE_FAILED, refused.kind());
        assertEquals(List.of("damage_type tptest:a"), refused.keys());
        assertEquals("reached the write", refused.getCause().getMessage());
        assertEquals(List.of(), refused.residues());
    }

    @Test
    void handlersOfAnotherOwnerOfTheSameNameNeverRun() throws Exception {
        compose(other, event -> {
            throw new IllegalStateException("not mine");
        });
        assertEquals(List.of(), check().check(own, ID, PLAIN), "no handler at all");
        compose(own, event -> copyLava(event, "minecraft:lava"));
        assertEquals(List.of(), check().check(own, ID, PLAIN));
        assertEquals(Kind.HANDLER_FAILED, assertThrows(RegistryRefusedException.class, () -> check().check(other, ID, PLAIN)).kind());
    }

    @Test
    void aHandlerThatThrowsRefusesWithItsMessage() {
        compose(own, event -> {
            throw new NoSuchFieldError("gone");
        });
        var refused = assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, FORCE));
        assertEquals(Kind.HANDLER_FAILED, refused.kind());
        assertTrue(refused.getMessage().contains("gone"), refused.getMessage());
    }

    @Test
    void theSameKeyTwiceIsRefusedAlsoWhenItExists() {
        compose(own, event -> {
            copyLava(event, "minecraft:lava");
            copyLava(event, "minecraft:lava");
        });
        assertEquals(Kind.DUPLICATE_KEY, assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, PLAIN)).kind());
    }

    @Test
    void copyFromSeesTheEntriesOfTheSameEvent() {
        compose(own, event -> {
            event.registry().registerWith(key("tptest:a"), factory -> factory.copyFrom(key("minecraft:lava")).exhaustion(7F));
            event.registry().registerWith(key("tptest:b"), factory -> {
                var builder = factory.copyFrom(key("tptest:a"));
                assertEquals(7F, builder.exhaustion());
            });
        });
        var refused = assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, FORCE));
        assertEquals(Kind.WRITE_FAILED, refused.kind(), refused.getMessage());
    }

    @Test
    void theRecorderIsClosedAfterTheEvent() throws Exception {
        var kept = new AtomicReference<RegistryComposeEvent<DamageType, DamageTypeRegistryEntry.Builder>>();
        compose(own, event -> {
            kept.set(event);
            copyLava(event, "minecraft:lava");
        });
        check().check(own, ID, PLAIN);
        assertThrows(IllegalStateException.class, () -> copyLava(kept.get(), "tptest:late"));
    }

    @Test
    void entryAddHandlersAreReportedAndNotRun() throws Exception {
        var type = (AbstractLifecycleEventType<BootstrapContext, RegistryEntryAddEvent<DamageType, DamageTypeRegistryEntry.Builder>, ?>) (Object) PaperRegistryListenerManager.INSTANCE.getRegistryValueAddEventType(RegistryEvents.DAMAGE_TYPE);
        register(type, own, event -> {
            throw new IllegalStateException("must not run");
        });
        assertEquals(List.of(new FeatureFinding(ID, Feature.REGISTRY_MODIFY, Support.WORKS, "minecraft:damage_type")), check().check(own, ID, PLAIN));
        assertEquals(List.of(), check().check(other, ID, PLAIN));
    }

    @Test
    void aRegistryOutsideTheWhitelistIsRefusedEvenWithForce() {
        var type = (AbstractLifecycleEventType<BootstrapContext, RegistryComposeEvent<GameEvent, GameEventRegistryEntry.Builder>, ?>) RegistryEvents.GAME_EVENT.compose();
        register(type, own, event -> event.registry().register(TypedKey.create(RegistryKey.GAME_EVENT, Key.key("tptest:ring")), builder -> builder.range(4)));
        assertEquals(Kind.MISSING_KEYS, assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, PLAIN)).kind());
        var refused = assertThrows(RegistryRefusedException.class, () -> check().check(own, ID, FORCE));
        assertEquals(Kind.UNSUPPORTED_REGISTRY, refused.kind());
        assertEquals(DataProblem.UNSUPPORTED_REGISTRY, refused.problem());
    }

    @Test
    void everyVanillaEnchantmentDecodedAgainIsTheSameAndOthersAreNot() {
        var values = new EncodedValues(() -> server.access().createSerializationContext(NbtOps.INSTANCE));
        var registry = (MappedRegistry<net.minecraft.world.item.enchantment.Enchantment>) server.access().lookupOrThrow(Registries.ENCHANTMENT);
        var codec = ServerRegistries.codec(Registries.ENCHANTMENT);
        var ops = server.access().createSerializationContext(NbtOps.INSTANCE);
        for (var value : registry) {
            var again = codec.orElseThrow().parse(ops, codec.orElseThrow().encodeStart(ops, value).getOrThrow()).getOrThrow();
            assertTrue(values.same(codec, again, value), () -> String.valueOf(registry.getKey(value)));
        }
        var first = registry.byId(0);
        assertFalse(values.same(codec, first, registry.byId(1)));
        assertTrue(values.same(Optional.empty(), new GameEventOf(4), new GameEventOf(4)), "without a codec equal objects are the same");
        assertFalse(values.same(Optional.empty(), new GameEventOf(4), new GameEventOf(5)));
        assertNotEquals(Optional.empty(), values.unsendable(Optional.empty(), first));
    }

    private record GameEventOf(int radius) {
    }

    @Test
    void anUnchangedGameEventIsNotReported() throws Exception {
        var type = (AbstractLifecycleEventType<BootstrapContext, RegistryComposeEvent<GameEvent, GameEventRegistryEntry.Builder>, ?>) RegistryEvents.GAME_EVENT.compose();
        var range = new int[]{BuiltInRegistries.GAME_EVENT.getValue(Identifier.withDefaultNamespace("shriek")).notificationRadius()};
        register(type, own, event -> event.registry().register(TypedKey.create(RegistryKey.GAME_EVENT, Key.key("minecraft:shriek")), builder -> builder.range(range[0])));
        assertEquals(List.of(), check().check(own, ID, PLAIN));
        range[0]++;
        assertEquals(List.of(new FeatureFinding(ID, Feature.REGISTRY, Support.WORKS, "game_event minecraft:shriek")), check().check(own, ID, PLAIN));
    }

    /** Arrays are equal only to themselves, like the tag sets inside an enchantment. */
    @Test
    void theDecisionUsesTheEncodedFormAndNotObjectEquality() throws Exception {
        ResourceKey<Registry<int[]>> name = ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("tptest", "arrays"));
        var registry = new MappedRegistry<>(name, Lifecycle.stable());
        var one = ResourceKey.create(name, Identifier.fromNamespaceAndPath("tptest", "one"));
        var two = ResourceKey.create(name, Identifier.fromNamespaceAndPath("tptest", "two"));
        registry.register(one, new int[]{1}, RegistrationInfo.BUILT_IN);
        registry.register(two, new int[]{2}, RegistrationInfo.BUILT_IN);
        registry.freeze();
        Codec<int[]> codec = Codec.INT.xmap(value -> new int[]{value}, array -> array[0]);
        var recording = new Recording<>(registry, Optional.of(codec),
            List.of(new RecordedEntry<>(one, new int[]{1}, null), new RecordedEntry<>(two, new int[]{3}, null)));
        var source = new ComposeSource() {
            @Override
            public List<Recording<?>> record(BootstrapContext owner) {
                return List.of(recording);
            }

            @Override
            public List<String> entryAddRegistries(BootstrapContext owner) {
                return List.of();
            }
        };
        var values = new EncodedValues(() -> NbtOps.INSTANCE);
        var forced = new ForcedRegistration(Internals.resolve().registries(), new RegistryWriter(Internals.resolve().registries(), ApiValues.NONE), values,
            () -> connections, new LoginHold(), new ReentrantLock(), millis -> {
            }, DataProblem::english);
        assertEquals(List.of(new FeatureFinding(ID, Feature.REGISTRY, Support.WORKS, "tptest:arrays tptest:two")),
            new RegistryCheck(source, values, forced).check(own, ID, PLAIN));
    }

    @Test
    void everyWhitelistedRegistryExistsAndHasACodec() {
        assertEquals(9, ForcedRegistration.WHITELIST.size());
        for (var key : ForcedRegistration.WHITELIST) {
            assertTrue(server.access().lookup((ResourceKey) key).isPresent(), key.toString());
            assertTrue(ServerRegistries.codec((ResourceKey) key).isPresent(), key.toString());
        }
    }
}
