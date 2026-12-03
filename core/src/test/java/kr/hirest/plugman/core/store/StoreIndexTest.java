package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.PluginId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StoreIndexTest {
    private static final String ONE = "1".repeat(64);
    private static final String TWO = "2".repeat(64);
    private static final PluginId A = new PluginId("Alpha");

    private static StoreIndex.Snapshot twoJars() {
        return StoreIndex.Snapshot.EMPTY
            .withJar(ONE, new StoreIndex.Meta("1", 10, Instant.parse("2026-01-01T00:00:00Z")))
            .withJar(TWO, new StoreIndex.Meta("2", 20, Instant.parse("2026-01-02T00:00:00Z")));
    }

    @Test
    void writingAndReadingGivesTheSameIndex() {
        var snapshot = twoJars().running(A, ONE, "C:/x/Alpha.jar").running(A, TWO, null);
        assertEquals(snapshot, StoreIndex.parse(StoreIndex.json(snapshot)));
        assertEquals(TWO, snapshot.plugins().get("alpha").running());
        assertEquals(List.of(ONE), snapshot.plugins().get("alpha").history());
        assertEquals("C:/x/Alpha.jar", snapshot.plugins().get("alpha").origin());
    }

    @Test
    void anOldRunningJarThatIsGoneDoesNotComeBackAsHistory() {
        var snapshot = twoJars().running(A, ONE, null).without(Set.of(ONE)).running(A, TWO, null);
        assertEquals(List.of(), snapshot.plugins().get("alpha").history());
        assertNull(StoreIndex.Snapshot.EMPTY.running(A, ONE, null).without(Set.of(ONE)).plugins().get("alpha").running());
    }

    @Test
    void aKeptJarJoinsTheHistoryButNeverReplacesTheRunningOne() {
        var snapshot = twoJars().running(A, ONE, null).kept(A, TWO);
        assertEquals(ONE, snapshot.plugins().get("alpha").running());
        assertEquals(List.of(TWO), snapshot.plugins().get("alpha").history());
        assertEquals(snapshot, snapshot.kept(A, ONE));
    }

    @Test
    void damagedTextIsRefused() {
        var good = StoreIndex.json(twoJars().running(A, ONE, null));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse(""));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse("[]"));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse(good.replace("\"format\": 1", "\"format\": 2")));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse(good.replace(ONE, "not-a-sha")));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse(good.replace("\"size\": 10", "\"size\": \"big\"")));
        assertThrows(RuntimeException.class, () -> StoreIndex.parse(good.replace("\"history\"", "\"other\"")));
        assertEquals(Map.of(), StoreIndex.parse(StoreIndex.json(StoreIndex.Snapshot.EMPTY)).jars());
    }
}
