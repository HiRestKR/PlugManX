package kr.hirest.plugman.core.leak;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Makes the test JVM collect class loaders without asking for a collection: a loader that defined a class is freed only by
 * a collection that unloads classes, and allocating large arrays until the heap is full starts one.
 */
public final class GcSupport {
    private static final int CHUNK_BYTES = 8 << 20;
    private static final int CHUNKS = 128;

    private GcSupport() {
    }

    /**
     * True when every reference is cleared before the limit ends.
     */
    public static boolean awaitCleared(Duration limit, Collection<? extends WeakReference<?>> references)
        throws InterruptedException {
        var deadline = System.nanoTime() + limit.toNanos();
        while (!allCleared(references)) {
            if (System.nanoTime() > deadline) return false;
            pressure();
            Thread.sleep(20);
        }
        return true;
    }

    public static boolean awaitCleared(Duration limit, WeakReference<?>... references) throws InterruptedException {
        return awaitCleared(limit, List.of(references));
    }

    private static boolean allCleared(Collection<? extends WeakReference<?>> references) {
        for (var reference : references) if (reference.get() != null) return false;
        return true;
    }

    private static void pressure() {
        var held = new ArrayList<byte[]>();
        try {
            for (var i = 0; i < CHUNKS; i++) held.add(new byte[CHUNK_BYTES]);
        } catch (OutOfMemoryError full) {
            // Intended: a full heap is what makes the collector unload classes. Nothing here depends on the error.
        } finally {
            held.clear();
        }
    }
}
