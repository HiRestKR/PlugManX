package kr.hirest.plugman.core.testkit;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Time that moves only when a test or a {@link FakeTasks} tick moves it.
 */
public final class VirtualClock implements InstantSource {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private final AtomicLong nanos = new AtomicLong();

    @Override
    public Instant instant() {
        return START.plusNanos(nanos());
    }

    /**
     * Same meaning as {@link System#nanoTime()}.
     */
    public long nanos() {
        return nanos.get();
    }

    public void advance(Duration duration) {
        if (duration.isNegative()) throw new IllegalArgumentException("time cannot go back");
        nanos.addAndGet(duration.toNanos());
    }
}
