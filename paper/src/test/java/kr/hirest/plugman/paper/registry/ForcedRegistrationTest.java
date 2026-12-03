package kr.hirest.plugman.paper.registry;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.RegistryInternals;
import kr.hirest.plugman.paper.data.DataProblem;
import kr.hirest.plugman.paper.registry.RegistryRefusedException.Kind;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForcedRegistrationTest {
    private static final PluginId ID = new PluginId("Target");

    private final RegistryInternals in = Internals.resolve().registries();
    private final MappedRegistry<DamageType> damage = RegistryWriterTest.registry(Registries.DAMAGE_TYPE);
    private final MappedRegistry<Enchantment> enchantments = RegistryWriterTest.registry(Registries.ENCHANTMENT);
    private final EncodedValues values = new EncodedValues(() -> VanillaServer.get().access().createSerializationContext(NbtOps.INSTANCE));
    private final LoginHold logins = new LoginHold();
    private final ReentrantLock lock = new ReentrantLock();
    private final RecordedEntry<DamageType> a = RegistryWriterTest.damage("a");
    private final RecordedEntry<DamageType> b = RegistryWriterTest.damage("b");
    private final List<String> order = new ArrayList<>();
    private RegistryImage<DamageType> image;
    private Runnable afterWait = () -> {
    };
    private Connections connections = new Connections(0, 0, 0);

    @BeforeEach
    void remember() {
        image = RegistryImage.of(in, damage);
    }

    @AfterEach
    void takeOut() {
        assertEquals(List.of(), image.restore(List.of(a, b)));
    }

    private ForcedRegistration forced() {
        var writer = new RegistryWriter(in, ApiValues.NONE, at -> {
            assertThrows(IllegalStateException.class, logins::hold, "logins are held at " + at);
            assertTrue(lock.isHeldByCurrentThread(), "readers are kept out at " + at);
            order.add(at.name());
        });
        return new ForcedRegistration(in, writer, values, () -> {
            assertThrows(IllegalStateException.class, logins::hold, "held before anybody is counted");
            order.add("count");
            return connections;
        }, logins, lock, millis -> {
            order.add("wait");
            afterWait.run();
        }, DataProblem::english);
    }

    private Kind refusal(List<Recording<?>> missing) {
        var ids = List.copyOf(in.byId(damage));
        var refused = assertThrows(RegistryRefusedException.class, () -> forced().register(ID, missing));
        assertEquals(ids, List.copyOf(in.byId(damage)));
        assertTrue(in.frozen(damage));
        logins.hold().close();
        assertFalse(lock.isLocked());
        return refused.kind();
    }

    @Test
    void registersAllAndNamesThemWithTheTagLimit() throws Exception {
        var findings = forced().register(ID, List.of(RegistryWriterTest.group(damage, List.of(a, b))));
        assertSame(a.value(), damage.getValue(a.key()));
        assertSame(b.value(), damage.getValue(b.key()));
        assertEquals(1, findings.size());
        assertEquals(Feature.REGISTRY, findings.getFirst().feature());
        assertEquals(Support.FORCE_ONLY, findings.getFirst().support());
        assertEquals(DataProblem.FORCED.english(List.of("damage_type tptest:a, damage_type tptest:b")), findings.getFirst().evidence());
        assertEquals("count", order.getFirst());
        logins.hold().close();
        assertFalse(lock.isLocked());
    }

    @Test
    void aPlayerRefusesAtOnceAndAnOpenOrPendingConnectionAfterTwoSeconds() {
        var group = List.<Recording<?>>of(RegistryWriterTest.group(damage, List.of(a)));
        connections = new Connections(1, 1, 0);
        assertEquals(Kind.PLAYERS_ONLINE, refusal(group));
        assertEquals(List.of("count"), order);
        for (var now : List.of(new Connections(0, 1, 0), new Connections(0, 0, 1))) {
            order.clear();
            connections = now;
            assertEquals(Kind.PLAYERS_ONLINE, refusal(group), now.toString());
            assertEquals(100, order.stream().filter("wait"::equals).count());
            assertEquals(201, order.size(), "no step of the write ran");
        }
    }

    @Test
    void aPingThatEndsWhileWaitingDoesNotRefuse() throws Exception {
        connections = new Connections(0, 1, 0);
        afterWait = () -> connections = new Connections(0, 0, 0);
        forced().register(ID, List.of(RegistryWriterTest.group(damage, List.of(a))));
        assertEquals(List.of("count", "wait", "count", "OPEN"), order.subList(0, 4));
        assertSame(a.value(), damage.getValue(a.key()));
    }

    @Test
    void anExistingKeyOrValueIsADuplicate() {
        var lava = damage.getAny().orElseThrow();
        assertEquals(Kind.DUPLICATE_KEY, refusal(List.of(RegistryWriterTest.group(damage, List.of(a, new RecordedEntry<>(lava.key(), new DamageType("x", 1F), null))))));
        assertEquals(Kind.DUPLICATE_KEY, refusal(List.of(RegistryWriterTest.group(damage, List.of(new RecordedEntry<>(a.key(), lava.value(), null))))));
        assertEquals(Kind.DUPLICATE_KEY, refusal(List.of(RegistryWriterTest.group(damage, List.of(a, new RecordedEntry<>(a.key(), b.value(), null))))));
        assertEquals(Kind.DUPLICATE_KEY, refusal(List.of(RegistryWriterTest.group(damage, List.of(a, new RecordedEntry<>(b.key(), a.value(), null))))));
        assertEquals(List.of(), order);
    }

    @Test
    void aValueThatNoClientCouldBeSentIsRefusedBeforeTheWrite() {
        var sharpness = enchantments.getValueOrThrow(Enchantments.SHARPNESS);
        var d = sharpness.definition();
        var broken = new Enchantment(sharpness.description(),
            new Enchantment.EnchantmentDefinition(d.supportedItems(), d.primaryItems(), 5_000_000, d.maxLevel(), d.minCost(), d.maxCost(), d.anvilCost(), d.slots()),
            HolderSet.direct(), sharpness.effects());
        var entry = new RecordedEntry<>(RegistryWriterTest.key(Registries.ENCHANTMENT, "broken"), broken, null);
        assertEquals(Kind.INVALID_VALUE, refusal(List.of(RegistryWriterTest.group(damage, List.of(a)), RegistryWriterTest.group(enchantments, List.of(entry)))));
        assertEquals(List.of(), order);
    }

    @Test
    void aValueThatCouldNotBeBuiltIsRefused() {
        assertEquals(Kind.INVALID_VALUE, refusal(List.of(RegistryWriterTest.group(damage, List.of(a, new RecordedEntry<>(b.key(), null, new IllegalStateException("no")))))));
    }

    @Test
    void anOpenRegistryIsNotTouched() {
        in.frozen(damage, false);
        try {
            var refused = assertThrows(RegistryRefusedException.class, () -> forced().register(ID, List.of(RegistryWriterTest.group(damage, List.of(a)))));
            assertEquals(Kind.UNAVAILABLE, refused.kind());
            assertEquals(DataProblem.REGISTRY_OPEN, refused.problem());
        } finally {
            in.frozen(damage, true);
        }
    }
}
