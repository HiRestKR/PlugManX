package kr.hirest.plugman.paper.leak;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;

/**
 * Makes the test JVM collect class loaders without asking for a collection: a loader that defined a class is freed only
 * by a collection that unloads classes, and allocating large arrays until the heap is full starts one.
 */
final class Gc {
    private static final int CHUNK_BYTES = 8 << 20;
    private static final int CHUNKS = 128;

    private Gc() {
    }

    /** True when the reference is cleared before the limit ends. */
    static boolean awaitCleared(Duration limit, WeakReference<?> reference) throws InterruptedException {
        var deadline = System.nanoTime() + limit.toNanos();
        while (reference.get() != null) {
            if (System.nanoTime() > deadline) return false;
            pressure();
            Thread.sleep(20);
        }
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
