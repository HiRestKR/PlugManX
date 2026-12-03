package kr.hirest.plugman.core.leak;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Where the tracker gets its canaries. The real one is {@link LeakCanary}; tests bring their own to decide when a
 * canary counts as collected.
 */
public interface CanarySource {
    /**
     * Lets go of up to {@code count} canary loaders and hands out weak references to them, nothing else. Call it only
     * after the class loaders under watch were unloaded, so that a collection that frees a canary started later.
     */
    List<WeakReference<ClassLoader>> release(int count);
}
