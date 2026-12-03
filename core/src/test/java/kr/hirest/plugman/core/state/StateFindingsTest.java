package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;
import kr.hirest.plugman.core.testkit.FakeStateTypes;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the defects that the review of the state vault found; the number is the number of the finding.
 */
class StateFindingsTest {
    private static final List<Reason> UNREAD_A = List.of(Reason.of(MessageKey.STATE_UNREAD, "Plug", "a"));

    private final StateFixture fx = new StateFixture();

    private List<Reason> close() {
        return fx.vault.close(StateFixture.OP);
    }

    /**
     * A list of the JDK around a list of the plugin, with one element.
     */
    private static List<String> pluginList(Supplier<String> element) {
        return Collections.unmodifiableList(new AbstractList<>() {
            @Override
            public int size() {
                return 1;
            }

            @Override
            public String get(int index) {
                return element.get();
            }
        });
    }

    // ---- 13 ----

    @Test
    void finding13whatTheFailedVersionReadIsUnreadAgainAfterARollback() {
        fx.open().put("a", 1);
        fx.seal().get("a");
        fx.vault.rolledBack(StateFixture.PLUG);
        assertTrue(fx.vault.reader(StateFixture.PLUG).orElseThrow().afterRollback());
        assertEquals(UNREAD_A, close());
        fx.open().put("a", 1);
        fx.seal().get("a");
        fx.vault.rolledBack(StateFixture.PLUG);
        fx.vault.reader(StateFixture.PLUG).orElseThrow().get("a");
        assertEquals(List.of(), close(), "the restored version read it");
    }

    // ---- 14 ----

    @Test
    void finding14aReadWithTheWrongTypeLeavesTheKeyUnread() {
        fx.open().put("a", 1);
        var reader = fx.seal();
        assertTrue(reader.get("a", String.class).isEmpty());
        assertEquals(UNREAD_A, close());
        fx.open().put("a", 1);
        reader = fx.seal();
        assertTrue(reader.get("a", String.class).isEmpty());
        assertEquals(1, reader.get("a", int.class).orElseThrow());
        assertEquals(List.of(), close());
    }

    // ---- 15 ----

    @Test
    void finding15uriAndLocaleCountTheirText() {
        var writer = fx.open();
        var uri = URI.create("x:" + "a".repeat(5_000_000));
        assertTrue(assertThrows(StateRejectedException.class, () -> writer.put("u", uri)).getMessage().contains("8 MiB"));
        var locale = Locale.of("a".repeat(5_000_000));
        assertTrue(assertThrows(StateRejectedException.class, () -> writer.put("l", locale)).getMessage().contains("8 MiB"));
        writer.put("u", URI.create("x:y"));
        writer.put("l", Locale.KOREA);
    }

    // ---- 16 ----

    @Test
    void finding16aPutInsideAPutOfTheSameKeyDoesNotBreakTheTotals() {
        var writer = fx.open();
        var big = "a".repeat(3_500_000);
        var value = pluginList(() -> {
            writer.put("k", big);
            return "x";
        });
        for (var i = 0; i < 4; i++) writer.put("k", value);
        writer.put("other", big);
        assertThrows(StateRejectedException.class, () -> writer.put("third", big), "the limit still holds");
        assertEquals(List.of("x"), fx.seal().get("k").orElseThrow());
    }

    @Test
    void finding16aPutInsideAPutOfAnotherKeyCannotPassTheLimit() {
        var writer = fx.open();
        var nested = pluginList(() -> {
            writer.put("inner", "a".repeat(3_000_000));
            return "b".repeat(3_000_000);
        });
        assertTrue(assertThrows(StateRejectedException.class, () -> writer.put("outer", nested)).getMessage().contains("8 MiB"));
        assertEquals(1, fx.logged.size());
        assertEquals(List.of("inner"), List.copyOf(fx.seal().keys()));
    }

    @Test
    void finding16sealDoesNotWaitForAPluginThatIsBeingRead() {
        var writer = fx.open();
        var sealed = pluginList(() -> {
            try {
                CompletableFuture.runAsync(fx.vault::seal).get(60, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalArgumentException(e);
            }
            return "x";
        });
        assertEquals(IllegalStateException.class, assertThrows(RuntimeException.class, () -> writer.put("k", sealed)).getClass());
        assertFalse(fx.vault.reader(StateFixture.PLUG).isPresent());
    }

    // ---- 4: the server's own types ----

    private static StateFixture broken(boolean judge, boolean encode) {
        var real = new FakeStateTypes();
        return new StateFixture(new StateTypes() {
            @Override
            public boolean isServerClass(Class<?> c) {
                if (judge) throw new NoClassDefFoundError("x");
                return real.isServerClass(c);
            }

            @Override
            public Optional<Encoded> encode(Object o) {
                if (encode) throw new NoSuchMethodError("x");
                return real.encode(o);
            }

            @Override
            public Object decode(Encoded e) {
                throw new StackOverflowError();
            }
        });
    }

    private static void rejectedFor(String error, StateFixture fixture, Object value) {
        var writer = fixture.open();
        var thrown = assertThrows(StateRejectedException.class, () -> writer.put("a", value));
        assertTrue(thrown.getMessage().contains(error), thrown.getMessage());
        assertEquals(1, fixture.logged.size());
    }

    @Test
    void finding4anErrorOfTheServerTypesOrOfAContainerIsARejection() {
        rejectedFor("java.lang.NoClassDefFoundError", broken(true, false), FakeStateTypes.Weather.RAIN);
        rejectedFor("java.lang.NoClassDefFoundError", broken(true, false), new AbstractList<String>() {
            @Override
            public int size() {
                return 0;
            }

            @Override
            public String get(int index) {
                return "";
            }
        });
        rejectedFor("java.lang.NoSuchMethodError", broken(false, true), new FakeStateTypes.Place("w", 1));
        rejectedFor("java.lang.StackOverflowError", new StateFixture(), pluginList(() -> {
            throw new StackOverflowError();
        }));
    }

    @Test
    void finding4anErrorWhileRebuildingIsUnread() {
        var fixture = broken(false, false);
        fixture.open().put("a", new FakeStateTypes.Place("w", 1));
        assertTrue(fixture.seal().get("a").isEmpty());
        assertEquals(List.of(Reason.of(MessageKey.STATE_UNREAD, "Plug", "a (java.lang.StackOverflowError)")), fixture.vault.close(StateFixture.OP));
    }
}
