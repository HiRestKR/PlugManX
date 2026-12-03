package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.testkit.FakeStateTypes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateValuesTest {
    private final StateFixture fx = new StateFixture();

    private static Object roundTrip(Object value) {
        return new StateFixture().roundTrip(value);
    }

    static Stream<Object> allowed() {
        var zone = ZoneId.of("Asia/Seoul");
        return Stream.of("text", "", true, (byte) 1, (short) 2, 'c', 3, 4L, 5.5f, 6.5d, BigInteger.TEN.pow(40),
            new BigDecimal("1.25"), UUID.fromString("00000000-0000-0000-0000-000000000042"),
            Instant.parse("2026-01-01T00:00:00Z"), Duration.ofSeconds(90), LocalDate.of(2026, 1, 2),
            LocalTime.of(3, 4), LocalDateTime.of(2026, 1, 2, 3, 4), ZonedDateTime.of(2026, 1, 2, 3, 4, 5, 6, zone),
            OffsetDateTime.of(2026, 1, 2, 3, 4, 5, 6, ZoneOffset.ofHours(9)), URI.create("https://example.org/a"),
            Locale.KOREA, new boolean[]{true, false}, new byte[]{1, 2}, new short[]{1}, new char[]{'a'},
            new int[]{1, 2}, new long[]{1L}, new float[]{1f}, new double[]{1d}, FakeStateTypes.Weather.RAIN,
            TimeUnit.SECONDS, new FakeStateTypes.Place("world", 3));
    }

    @ParameterizedTest
    @MethodSource("allowed")
    void everyAllowedTypeComesBackEqual(Object value) {
        var back = roundTrip(value);
        assertTrue(Objects.deepEquals(value, back), () -> value + " came back as " + back);
        assertEquals(value.getClass(), back.getClass());
    }

    @Test
    void containersAreRebuiltAsArrayListLinkedHashSetAndLinkedHashMap() {
        var map = new LinkedHashMap<Object, Object>();
        map.put("s", List.of(1, 2));
        map.put(7, Set.of("a"));
        map.put(8L, Map.of("x", 1.5));
        map.put(UUID.fromString("00000000-0000-0000-0000-000000000001"), new int[]{4});
        map.put(FakeStateTypes.Weather.CLEAR, "enum key");
        map.put(TimeUnit.DAYS, new FakeStateTypes.Place("w", 1));
        var back = assertInstanceOf(Map.class, roundTrip(map));
        assertEquals(LinkedHashMap.class, back.getClass());
        assertEquals(List.copyOf(map.keySet()), List.copyOf(back.keySet()));
        assertEquals(ArrayList.class, back.get("s").getClass());
        assertEquals(List.of(1, 2), back.get("s"));
        assertEquals(LinkedHashSet.class, back.get(7).getClass());
        assertEquals(Set.of("a"), back.get(7));
        assertTrue(Objects.deepEquals(new int[]{4}, back.get(UUID.fromString("00000000-0000-0000-0000-000000000001"))));
    }

    @Test
    void jdkContainerClassesAreAcceptedAndComparatorsAreDropped() {
        var sorted = new TreeSet<>(Comparator.<Integer>reverseOrder());
        sorted.addAll(List.of(1, 3, 2));
        assertEquals(List.of(3, 2, 1), List.copyOf(assertInstanceOf(LinkedHashSet.class, roundTrip(sorted))));
        var enumMap = new EnumMap<FakeStateTypes.Weather, Integer>(FakeStateTypes.Weather.class);
        enumMap.put(FakeStateTypes.Weather.RAIN, 2);
        assertEquals(Map.of(FakeStateTypes.Weather.RAIN, 2), roundTrip(enumMap));
        assertEquals(List.of("a", "b"), roundTrip(Arrays.asList("a", "b")));
        assertEquals(List.of("a"), roundTrip(Collections.unmodifiableList(new ArrayList<>(List.of("a")))));
        assertEquals(Map.of("a", 1), roundTrip(new ConcurrentHashMap<>(Map.of("a", 1))));
        assertEquals(List.of(), roundTrip(List.of()));
    }

    @Test
    void containerOfTheServerIsAcceptedWhenTheServerSaysSo() {
        class ServerList extends ArrayList<String> {
        }
        StateTypes types = new StateTypes() {
            private final FakeStateTypes fake = new FakeStateTypes();

            @Override
            public boolean isServerClass(Class<?> c) {
                return c == ServerList.class || fake.isServerClass(c);
            }

            @Override
            public Optional<Encoded> encode(Object o) {
                return fake.encode(o);
            }

            @Override
            public Object decode(Encoded e) {
                return fake.decode(e);
            }
        };
        var list = new ServerList();
        list.add("kept");
        assertEquals(List.of("kept"), new StateFixture(types).roundTrip(list));
        assertThrows(StateRejectedException.class, () -> fx.open().put("k", list));
    }

    @Test
    void enumOfTheServerIsAcceptedThroughItsDeclaringClassEvenWithAConstantBody() {
        var types = new StateTypes() {
            @Override
            public boolean isServerClass(Class<?> c) {
                return c == Bodied.class;
            }

            @Override
            public Optional<Encoded> encode(Object o) {
                return Optional.empty();
            }

            @Override
            public Object decode(Encoded e) {
                throw new IllegalArgumentException();
            }
        };
        assertNotSame(Bodied.class, Bodied.WITH_BODY.getClass());
        assertEquals(Bodied.WITH_BODY, new StateFixture(types).roundTrip(Bodied.WITH_BODY));
        assertThrows(StateRejectedException.class, () -> fx.open().put("k", Bodied.WITH_BODY));
    }

    enum Bodied {
        WITH_BODY {
            @Override
            int value() {
                return 1;
            }
        };

        abstract int value();
    }

    @Test
    void theOriginalCanChangeAfterThePutWithoutChangingWhatIsHandedOver() {
        var inner = new ArrayList<>(List.of("a"));
        var set = new LinkedHashSet<>(Set.of(1));
        var map = new LinkedHashMap<String, Object>();
        map.put("list", inner);
        map.put("set", set);
        var array = new int[]{1, 2};
        var writer = fx.open();
        writer.put("map", map);
        writer.put("array", array);
        inner.add("changed");
        set.add(2);
        map.put("later", 1);
        array[0] = 99;
        var reader = fx.seal();
        assertEquals(Map.of("list", List.of("a"), "set", Set.of(1)), reader.get("map").orElseThrow());
        assertTrue(Objects.deepEquals(new int[]{1, 2}, reader.get("array").orElseThrow()));
    }

    @Test
    void everyGetIsAFreshCopyThatTheCallerMayChange() {
        var writer = fx.open();
        writer.put("list", new ArrayList<>(List.of("a")));
        writer.put("array", new byte[]{1});
        writer.put("place", new FakeStateTypes.Place("w", 1));
        var reader = fx.seal();
        @SuppressWarnings("unchecked") var first = (List<String>) reader.get("list").orElseThrow();
        first.add("mine");
        assertEquals(List.of("a"), reader.get("list").orElseThrow());
        var bytes = (byte[]) reader.get("array").orElseThrow();
        bytes[0] = 5;
        assertEquals(1, ((byte[]) reader.get("array").orElseThrow())[0]);
        assertNotSame(reader.get("place").orElseThrow(), reader.get("place").orElseThrow());
        assertNotSame(reader.get("list").orElseThrow(), reader.get("list").orElseThrow());
    }

    @Test
    void sharedButNotCyclicReferencesAreFine() {
        var shared = new ArrayList<>(List.of(1, 2));
        assertEquals(List.of(List.of(1, 2), List.of(1, 2)), roundTrip(new ArrayList<>(List.of(shared, shared))));
    }
}
