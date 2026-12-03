package kr.hirest.plugman.paper.lifecycle;

import java.lang.ref.WeakReference;

/**
 * A weak reference that is equal to another one for the same object, so it can sit in a hash set. A cleared reference
 * equals only itself. Used where a ledger must not keep an object alive after the server dropped it.
 */
final class WeakIdentity {
    private final WeakReference<Object> ref;
    private final int hash;

    WeakIdentity(Object referent) {
        ref = new WeakReference<>(referent);
        hash = System.identityHashCode(referent);
    }

    /** The object, or null once it was collected. */
    Object get() {
        return ref.get();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof WeakIdentity that) || hash != that.hash) return false;
        var mine = ref.get();
        return mine != null && mine == that.ref.get();
    }

    @Override
    public int hashCode() {
        return hash;
    }
}
