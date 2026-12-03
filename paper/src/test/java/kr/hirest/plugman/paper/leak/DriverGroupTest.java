package kr.hirest.plugman.paper.leak;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Review finding 10: {@code DriverManager.getDrivers()} runs foreign code on the main thread, so the probe must not call it. */
class DriverGroupTest {
    @Test
    void theCheapProbeHasNoGroupForJdbcDriversAndTheViewHasNoWayToAskForThem() {
        assertTrue(Arrays.stream(ServerView.class.getMethods()).noneMatch(method -> method.getName().equals("drivers")));
        assertTrue(Arrays.stream(LiveServerView.class.getDeclaredMethods()).noneMatch(method -> method.getName().equals("drivers")));
    }

    @Test
    void theNotFoundTextStillNamesTheDriversAsABlindSpot() {
        assertTrue(HolderText.BLIND_SPOTS.text().contains("JDBC drivers"));
        assertFalse(HolderText.WALK_NOT_FOUND.detailTemplate().isEmpty());
    }
}
