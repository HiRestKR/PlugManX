package kr.hirest.plugman.velocity.probe;

import java.time.Duration;
import java.util.Set;

/**
 * The limits of one graph walk. The walk works for {@code chunkNanos}, then rests for {@code parkNanos}: with the
 * standard 4 ms and 12 ms that is 25 % of one core.
 *
 * @param maxObjects   most objects the walk keeps track of
 * @param maxTime      wall-clock limit, rests included
 * @param elementCap   most elements read from one collection or array
 * @param transientFields {@code Class#field} names whose references the walk does not follow; none on the proxy
 */
record WalkSettings(int maxObjects, Duration maxTime, int elementCap, long chunkNanos, long parkNanos, Set<String> transientFields) {
    static WalkSettings standard() {
        return new WalkSettings(2_000_000, Duration.ofSeconds(10), 100_000, 3_000_000L, 12_000_000L, Set.of());
    }

    WalkSettings withMaxTime(Duration time) {
        return new WalkSettings(maxObjects, time.compareTo(maxTime) < 0 ? time : maxTime, elementCap, chunkNanos, parkNanos, transientFields);
    }

    WalkSettings withTransients(Set<String> fields) {
        return new WalkSettings(maxObjects, maxTime, elementCap, chunkNanos, parkNanos, fields);
    }
}
