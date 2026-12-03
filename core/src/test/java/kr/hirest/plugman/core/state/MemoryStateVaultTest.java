package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.testkit.FakeStateTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static kr.hirest.plugman.core.state.StateFixture.OP;
import static kr.hirest.plugman.core.state.StateFixture.PLUG;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryStateVaultTest {
    private static final PluginId OTHER = new PluginId("Other");
    private final StateFixture fx = new StateFixture();

    @Test
    void onlyOneOperationIsOpenAtATime() {
        fx.vault.open("one", Map.of(PLUG, "1.0"));
        var e = assertThrows(IllegalStateException.class, () -> fx.vault.open("two", Map.of(PLUG, "1.0")));
        assertTrue(e.getMessage().contains("one"), e.getMessage());
        fx.vault.close("one");
        fx.vault.open("two", Map.of(PLUG, "1.0"));
    }

    @Test
    void onlyAPluginThatIsBeingReloadedCanOwnValues() {
        fx.vault.open(OP, Map.of(PLUG, "1.0"));
        var e = assertThrows(IllegalArgumentException.class, () -> fx.vault.writer(OTHER));
        assertTrue(e.getMessage().contains("Other"), e.getMessage());
        assertNotNull(fx.vault.writer(new PluginId("PLUG")));
        assertTrue(fx.vault.reader(OTHER).isEmpty());
    }

    @Test
    void writersExistOnlyWhileTheOperationCollects() {
        assertThrows(IllegalStateException.class, () -> fx.vault.writer(PLUG));
        var writer = fx.open();
        fx.vault.seal();
        assertThrows(IllegalStateException.class, () -> fx.vault.writer(PLUG));
        assertThrows(IllegalStateException.class, () -> writer.put("late", 1));
    }

    @Test
    void valuesAreReadableOnlyAfterTheSavingIsSealed() {
        fx.open().put("a", 1);
        assertTrue(fx.vault.reader(PLUG).isEmpty());
        assertEquals(1, fx.seal().get("a").orElseThrow());
        fx.vault.seal();
        assertEquals(1, fx.vault.reader(PLUG).orElseThrow().get("a").orElseThrow());
    }

    @Test
    void aPluginThatSavedNothingGetsNoReader() {
        fx.vault.open(OP, Map.of(PLUG, "1.0", OTHER, "2.0"));
        fx.vault.writer(OTHER).put("x", 1);
        fx.vault.seal();
        assertTrue(fx.vault.reader(PLUG).isEmpty());
        assertEquals(Optional.of(1), fx.vault.reader(OTHER).orElseThrow().get("x"));
    }

    @Test
    void valuesOfOnePluginAreInvisibleToTheOther() {
        fx.vault.open(OP, Map.of(PLUG, "1.0", OTHER, "2.0"));
        fx.vault.writer(PLUG).put("mine", 1);
        fx.vault.writer(OTHER).put("yours", 2);
        fx.vault.seal();
        assertEquals(Set.of("mine"), fx.vault.reader(PLUG).orElseThrow().keys());
        assertEquals("2.0", fx.vault.reader(OTHER).orElseThrow().fromVersion());
    }

    @Test
    void theReaderTellsTheOldVersionAndWhetherTheOldJarIsBack() {
        fx.open().put("a", 1);
        var first = fx.seal();
        assertEquals("1.0", first.fromVersion());
        assertFalse(first.afterRollback());
        fx.vault.rolledBack(PLUG);
        assertTrue(fx.vault.reader(PLUG).orElseThrow().afterRollback());
        assertFalse(first.afterRollback());
        assertEquals(Optional.of(1), fx.vault.reader(PLUG).orElseThrow().get("a"));
    }

    @Test
    void keysKeepTheOrderOfSavingAndCannotBeChanged() {
        var writer = fx.open();
        writer.put("b", 1);
        writer.put("a", 2);
        var keys = fx.seal().keys();
        assertEquals(List.of("b", "a"), List.copyOf(keys));
        assertThrows(UnsupportedOperationException.class, () -> keys.add("x"));
        assertTrue(fx.seal().get("missing").isEmpty());
        assertTrue(fx.seal().get(null).isEmpty());
    }

    @Test
    void aTypedGetGivesTheValueOnlyForItsType() {
        var writer = fx.open();
        writer.put("n", 5);
        writer.put("s", "text");
        var reader = fx.seal();
        assertEquals(Optional.of(5), reader.get("n", Integer.class));
        assertEquals(Optional.of(5), reader.get("n", int.class));
        assertEquals(Optional.of(5), reader.get("n", Number.class));
        assertTrue(reader.get("n", String.class).isEmpty());
        assertTrue(reader.get("n", Long.class).isEmpty());
        assertEquals(Optional.of("text"), reader.get("s", CharSequence.class));
        assertTrue(reader.get("none", String.class).isEmpty());
    }

    @Test
    void closeThrowsEverythingAwayAndLateHandlesDoNothing() {
        var writer = fx.open();
        writer.put("a", 1);
        var reader = fx.seal();
        fx.vault.close(OP);
        assertTrue(fx.vault.reader(PLUG).isEmpty());
        assertTrue(reader.keys().isEmpty());
        assertTrue(reader.get("a").isEmpty());
        assertThrows(IllegalStateException.class, () -> writer.put("b", 2));
        assertThrows(IllegalStateException.class, () -> fx.vault.writer(PLUG));
        assertTrue(fx.vault.close(OP).isEmpty());
    }

    @Test
    void aWriterOfAnEarlierOperationCannotWriteIntoALaterOne() {
        var old = fx.open();
        fx.vault.close(OP);
        fx.vault.open("op-2", Map.of(PLUG, "1.1"));
        assertThrows(IllegalStateException.class, () -> old.put("a", 1));
        fx.vault.seal();
        assertTrue(fx.vault.reader(PLUG).isEmpty());
    }

    @Test
    void closeWithAnotherIdLeavesTheOpenOperationAloneAndDiscardIgnoresIds() {
        fx.open().put("a", 1);
        fx.vault.seal();
        assertTrue(fx.vault.close("other-op").isEmpty());
        assertTrue(fx.vault.reader(PLUG).isPresent());
        fx.vault.discard();
        assertTrue(fx.vault.reader(PLUG).isEmpty());
        fx.vault.discard();
        fx.vault.open("next", Map.of(PLUG, "1.0"));
    }

    @Test
    void closeBeforeSealingLeavesNothingAndReportsNothing() {
        fx.open().put("a", 1);
        assertTrue(fx.vault.close(OP).isEmpty());
        fx.vault.open(OP, Map.of(PLUG, "1.0"));
        fx.vault.seal();
        assertTrue(fx.vault.reader(PLUG).isEmpty());
    }

    @Test
    void closeReportsTheValuesThatNobodyRead() {
        var writer = fx.open();
        writer.put("a", 1);
        writer.put("b", 2);
        writer.put("c", 3);
        var reader = fx.seal();
        reader.get("a");
        reader.keys();
        var reasons = fx.vault.close(OP);
        assertEquals(1, reasons.size());
        assertEquals("state.unread", reasons.getFirst().key().path());
        assertEquals(List.of("Plug", "b, c"), reasons.getFirst().args());
    }

    @Test
    void closeReportsNothingWhenEverythingWasRead() {
        var writer = fx.open();
        writer.put("a", 1);
        var reader = fx.seal();
        reader.get("a", Integer.class);
        assertTrue(fx.vault.close(OP).isEmpty());
    }

    @Test
    void aValueThatTheServerCannotRebuildReadsEmptyAndCountsAsUnused() {
        StateTypes types = new StateTypes() {
            private final FakeStateTypes fake = new FakeStateTypes();

            @Override
            public boolean isServerClass(Class<?> c) {
                return fake.isServerClass(c);
            }

            @Override
            public Optional<Encoded> encode(Object o) {
                return fake.encode(o);
            }

            @Override
            public Object decode(Encoded e) {
                throw new IllegalStateException("world is gone");
            }
        };
        var broken = new StateFixture(types);
        var writer = broken.open();
        writer.put("place", new FakeStateTypes.Place("w", 1));
        writer.put("n", 1);
        var reader = broken.seal();
        assertTrue(reader.get("place").isEmpty());
        assertEquals(Optional.of(1), reader.get("n"));
        assertEquals(List.of("Plug", "place (java.lang.IllegalStateException)"), broken.vault.close(OP).getFirst().args());
    }

    @Test
    void aKeeperThatThrewHalfwayCanBeDroppedButOnlyBeforeSealing() {
        var writer = fx.open();
        writer.put("half", 1);
        fx.vault.drop(PLUG);
        writer.put("whole", 2);
        assertEquals(Set.of("whole"), fx.seal().keys());
        fx.vault.drop(PLUG);
        assertEquals(Set.of("whole"), fx.vault.reader(PLUG).orElseThrow().keys());
    }

    @Test
    void aReplacedValueIsReadLikeAnyOther() {
        var writer = fx.open();
        writer.put("a", 1);
        writer.put("a", 2);
        var reader = fx.seal();
        assertEquals(Optional.of(2), reader.get("a"));
        assertTrue(fx.vault.close(OP).isEmpty());
    }
}
