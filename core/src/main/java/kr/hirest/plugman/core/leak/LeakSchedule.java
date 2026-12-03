package kr.hirest.plugman.core.leak;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * When the tracker looks at an unload: 10 s, 30 s, 1, 2, 5, 10, 20, 30 min, then every 30 min up to 6 h. The cheap probe
 * runs at the first check and the deep probe at the fifth (5 min).
 */
final class LeakSchedule {
    static final int CHEAP_AT = 0;
    static final int DEEP_AT = 4;
    private static final List<Duration> OFFSETS = offsets();

    private LeakSchedule() {
    }

    static int checks() {
        return OFFSETS.size();
    }

    /**
     * The wait from check {@code index - 1} (from the unload for the first) to check {@code index}.
     */
    static Duration delayBefore(int index) {
        return index == 0 ? OFFSETS.getFirst() : OFFSETS.get(index).minus(OFFSETS.get(index - 1));
    }

    /**
     * Time from the unload to check {@code index}.
     */
    static Duration offset(int index) {
        return OFFSETS.get(index);
    }

    private static List<Duration> offsets() {
        var list = new ArrayList<>(List.of(Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(1),
            Duration.ofMinutes(2), Duration.ofMinutes(5), Duration.ofMinutes(10), Duration.ofMinutes(20),
            Duration.ofMinutes(30)));
        for (var minutes = 60; minutes <= 360; minutes += 30) list.add(Duration.ofMinutes(minutes));
        return List.copyOf(list);
    }
}
