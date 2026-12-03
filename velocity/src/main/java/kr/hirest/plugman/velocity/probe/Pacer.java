package kr.hirest.plugman.velocity.probe;

import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Keeps a background job to a share of one core: after {@code chunkNanos} of work it rests for {@code parkNanos}. The job
 * calls {@link #step()} between small pieces of work. One job, one thread.
 */
final class Pacer {
    /** A rest is taken in pieces, so that a cancel that does not interrupt is seen soon. */
    private static final long SLICE_NANOS = 5_000_000L;

    private final long chunkNanos;
    private final long parkNanos;
    private final LongSupplier nanos;
    private final BooleanSupplier cancelled;
    private long chunkEnd;

    Pacer(long chunkNanos, long parkNanos, LongSupplier nanos, BooleanSupplier cancelled) {
        this.chunkNanos = chunkNanos;
        this.parkNanos = parkNanos;
        this.nanos = nanos;
        this.cancelled = cancelled;
        this.chunkEnd = nanos.getAsLong() + chunkNanos;
    }

    /**
     * Rests when the chunk of work is used up.
     *
     * @return false when the job was cancelled, also while it rested; the job must stop
     */
    boolean step() {
        if (cancelled.getAsBoolean()) return false;
        if (nanos.getAsLong() < chunkEnd) return true;
        var until = nanos.getAsLong() + parkNanos;
        for (var left = parkNanos; left > 0; left = until - nanos.getAsLong()) {
            LockSupport.parkNanos(Math.min(left, SLICE_NANOS));
            if (Thread.interrupted() || cancelled.getAsBoolean()) return false;
        }
        chunkEnd = nanos.getAsLong() + chunkNanos;
        return true;
    }
}
