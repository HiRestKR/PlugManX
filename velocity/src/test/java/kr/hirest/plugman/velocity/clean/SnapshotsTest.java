package kr.hirest.plugman.velocity.clean;

import org.junit.jupiter.api.Test;

import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The bounded retry that reads the proxy's live collections: five tries, then the error goes to the caller's guard. */
class SnapshotsTest {
    @Test
    void aCopyThatMeetsAChangeIsTakenAgainUpToFiveTimes() {
        var calls = new AtomicInteger();
        assertThrows(ConcurrentModificationException.class, () -> Snapshots.<Integer>copy(() -> {
            calls.incrementAndGet();
            throw new ConcurrentModificationException();
        }));
        assertEquals(5, calls.get());
    }

    @Test
    void aLaterTryThatWorksIsEnough() {
        var calls = new AtomicInteger();
        var copy = Snapshots.<Integer>copy(() -> {
            if (calls.incrementAndGet() < 3) throw new ConcurrentModificationException();
            return List.of(1, 2);
        });
        assertEquals(List.of(1, 2), copy);
        assertEquals(3, calls.get());
    }
}
