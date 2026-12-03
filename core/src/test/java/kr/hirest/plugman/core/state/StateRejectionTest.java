package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.testkit.FakeStateTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StateRejectionTest {
    @TempDir
    static Path classes;
    static PluginFixture plugins;
    private final StateFixture fx = new StateFixture();

    @BeforeAll
    static void compilePlugin() throws IOException, URISyntaxException {
        plugins = PluginFixture.compile(classes);
    }

    private StateRejectedException rejected(Object value) {
        return assertThrows(StateRejectedException.class, () -> new StateFixture().open().put("k", value));
    }

    private static Arguments value(Object value) {
        return Arguments.of((Object) value);
    }

    static Stream<Arguments> notAllowed() {
        Runnable lambda = () -> {
        };
        return Stream.of(value(Optional.of(1)), value(Optional.empty()), value(String.class), value(new Object()),
            value(new StringBuilder("x")), value(Thread.currentThread()), value(lambda), value(new int[][]{{1}}),
            value(new String[]{"a"}), value(new Integer[]{1}), value(new Object[0]), value(new ArrayDeque<>(List.of(1))),
            value(Map.entry("a", 1)), value(new AtomicInteger(1)), value(FakeStateTypes.Weather.class));
    }

    @ParameterizedTest
    @MethodSource("notAllowed")
    void typesOutsideTheListAreRejectedWithKeyAndClassName(Object value) {
        var e = rejected(value);
        assertTrue(e.getMessage().contains("key 'k'"), e.getMessage());
        assertTrue(e.getMessage().contains(value.getClass().getName()), e.getMessage());
        assertEquals(value.getClass().getName(), e.typeName());
        assertEquals("k", e.path());
    }

    @Test
    void nullAndNullElementsAreRejected() {
        assertNull(rejected(null).typeName());
        var list = new ArrayList<>();
        list.add(null);
        assertEquals("k[0]", rejected(list).path());
        var map = new HashMap<String, Object>();
        map.put("a", null);
        assertEquals("k{a}", rejected(map).path());
        assertEquals("k{<key>}", assertThrows(StateRejectedException.class,
            () -> new StateFixture().open().put("k", new HashMap<>(Map.of(1.5, 1)))).path());
    }

    @ParameterizedTest
    @ValueSource(strings = {"data", "enum", "anonymous-map", "lambda", "nested", "big-decimal", "list-subclass", "enum-key"})
    void classesOfAPluginAreRejectedInEveryShape(String what) throws ReflectiveOperationException, IOException {
        var plugin = plugins.start();
        var e = assertThrows(StateRejectedException.class, () -> plugin.save(fx.open(), plugin.make(what)));
        assertTrue(e.typeName().startsWith("plug."), e.typeName());
        assertNull(e.getCause());
        assertEquals(0, e.getSuppressed().length);
    }

    @Test
    void theErrorNamesTheClassPathAndKeyOfTheNestedObject() throws ReflectiveOperationException, IOException {
        var plugin = plugins.start();
        var e = assertThrows(StateRejectedException.class, () -> plugin.save(fx.open(), plugin.make("nested")));
        assertEquals("plug.Plugin$Data", e.typeName());
        assertEquals("k[0]{k}[0]", e.path());
        assertTrue(e.getMessage().contains("plug.Plugin$Data") && e.getMessage().contains("k[0]{k}[0]"), e.getMessage());
        assertTrue(e.getMessage().contains("store a UUID"), e.getMessage());
    }

    @Test
    void aSubclassOfAnAllowedClassIsNotTheAllowedClass() throws ReflectiveOperationException, IOException {
        var plugin = plugins.start();
        var subclass = plugin.make("big-decimal");
        assertTrue(subclass instanceof BigDecimal);
        assertEquals(subclass.getClass().getName(), rejected(subclass).typeName());
        var local = new BigDecimal("2") {
        };
        assertEquals(local.getClass().getName(), rejected(local).typeName());
    }

    @Test
    void aServerThatCannotEncodeRejectsWithoutACause() {
        var types = new StateTypes() {
            @Override
            public boolean isServerClass(Class<?> c) {
                return false;
            }

            @Override
            public Optional<Encoded> encode(Object o) {
                throw new IllegalStateException("world is gone");
            }

            @Override
            public Object decode(Encoded e) {
                throw new IllegalStateException();
            }
        };
        var e = assertThrows(StateRejectedException.class, () -> new StateFixture(types).open().put("k", new Object()));
        assertNull(e.getCause());
        assertTrue(e.getMessage().contains("java.lang.IllegalStateException"), e.getMessage());
    }

    @Test
    void aRejectedPutIsLoggedAsAReasonEvenWhenThePluginCatchesIt() {
        var writer = fx.open();
        assertThrows(IllegalArgumentException.class, () -> writer.put("home", new Object()));
        assertEquals(1, fx.logged.size());
        assertEquals("state.rejected", fx.logged.getFirst().key().path());
        assertEquals(List.of("Plug", "home", "java.lang.Object"), fx.logged.getFirst().args());
    }

    @Test
    void aRejectedPutChangesNothing() {
        var writer = fx.open();
        writer.put("a", List.of(1));
        assertThrows(StateRejectedException.class, () -> writer.put("a", new ArrayList<>(List.of(1, new Object()))));
        assertThrows(StateRejectedException.class, () -> writer.put("b", new Object()));
        var reader = fx.seal();
        assertEquals(List.of(1), reader.get("a").orElseThrow());
        assertEquals(Set.of("a"), reader.keys());
    }

    @Test
    void thePathIsNeverCutEvenWhenKeyAndMapKeyAreLong() {
        var id = java.util.UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
        var e = assertThrows(StateRejectedException.class,
            () -> new StateFixture().open().put("homes", Map.of(id, List.of(1, 2, new Object()))));
        assertEquals("homes{" + id.toString().substring(0, 32) + "...}[2]", e.path());
        assertTrue(e.getMessage().contains(e.path()), e.getMessage());
        var longKey = "k".repeat(60);
        var cut = assertThrows(StateRejectedException.class,
            () -> new StateFixture().open().put(longKey, List.of(List.of(new Object()))));
        assertEquals("k".repeat(40) + "...[0][0]", cut.path());
    }

    @Test
    void cyclesAreRejected() {
        var self = new ArrayList<Object>();
        self.add(self);
        assertEquals("k[0]", rejected(self).path());
        var map = new HashMap<String, Object>();
        map.put("me", map);
        assertEquals("k{me}", rejected(map).path());
        var a = new ArrayList<Object>();
        var b = new ArrayList<Object>();
        a.add(b);
        b.add(a);
        assertTrue(rejected(a).getMessage().contains("contains itself"));
    }

    private static Object nested(int lists) {
        Object value = 1;
        for (var i = 0; i < lists; i++) value = List.of(value);
        return value;
    }

    @Test
    void depthEightIsTheLimit() {
        assertEquals(nested(7), fx.roundTrip(nested(7)));
        var e = rejected(nested(8));
        assertTrue(e.getMessage().contains("deeper than 8"), e.getMessage());
        assertEquals("k" + "[0]".repeat(8), e.path());
    }

    @Test
    void oneHundredThousandNodesAreTheLimit() {
        var ok = new ArrayList<Integer>(copies(99_999));
        fx.roundTrip(ok);
        assertTrue(rejected(new ArrayList<>(copies(100_000))).getMessage().contains("100000 values"));
    }

    private static List<Integer> copies(int n) {
        return copies(n, 7);
    }

    private static List<Integer> copies(int n, int value) {
        return java.util.Collections.nCopies(n, value);
    }

    @Test
    void eightMiBAreTheLimitWithTwoBytesPerCharAndThirtyTwoPerNode() {
        assertEquals(4_194_287, ((String) fx.roundTrip("a".repeat(4_194_287))).length());
        assertTrue(rejected("a".repeat(4_194_288)).getMessage().contains("8 MiB"));
        var fresh = new StateFixture();
        fresh.open().put("k", new byte[8_388_574]);
        assertTrue(assertThrows(StateRejectedException.class,
            () -> new StateFixture().open().put("k", new byte[8_388_575])).getMessage().contains("8 MiB"));
    }

    @Test
    void theLimitsAreSharedByAllPutsOfOnePluginAndAReplacedKeyGivesItsShareBack() {
        var writer = fx.open();
        writer.put("a", new ArrayList<>(copies(60_000, 1)));
        assertThrows(StateRejectedException.class, () -> writer.put("b", new ArrayList<>(copies(60_000, 1))));
        writer.put("b", new ArrayList<>(copies(39_000, 1)));
        writer.put("a", List.of(1));
        writer.put("c", new ArrayList<>(copies(60_000, 1)));
        var reader = fx.seal();
        assertEquals(Set.of("a", "b", "c"), reader.keys());
        assertEquals(List.of(1), reader.get("a").orElseThrow());
    }

    @Test
    void thousandAndTwentyFourKeysAreTheLimitButAKeyCanBeReplaced() {
        var writer = fx.open();
        for (var i = 0; i < 1_024; i++) writer.put("key" + i, i);
        var e = assertThrows(StateRejectedException.class, () -> writer.put("one-more", 1));
        assertTrue(e.getMessage().contains("1024 keys"), e.getMessage());
        writer.put("key5", "replaced");
        assertEquals("replaced", fx.seal().get("key5").orElseThrow());
    }

    @Test
    void aKeyIsAtMost128CharsAndNeitherNullNorEmpty() {
        var writer = fx.open();
        writer.put("k".repeat(128), 1);
        assertThrows(StateRejectedException.class, () -> writer.put("k".repeat(129), 1));
        assertThrows(StateRejectedException.class, () -> writer.put("", 1));
        assertThrows(StateRejectedException.class, () -> writer.put(null, 1));
        assertTrue(assertThrows(StateRejectedException.class, () -> writer.put("k".repeat(129), 1)).getMessage().length() < 200);
    }

    @Test
    void theExceptionHasNoStackTraceSoItCannotKeepFramesOfAPluginAlive() {
        var e = rejected(new Object());
        assertEquals(0, e.getStackTrace().length);
    }
}
