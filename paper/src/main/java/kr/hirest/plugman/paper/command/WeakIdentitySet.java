package kr.hirest.plugman.paper.command;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.Set;

/**
 * A set of objects by identity that does not keep them alive. Brigadier nodes compare by content, and a node that left
 * the tree must not be held by a tag. Main thread only.
 */
final class WeakIdentitySet<T> {
    private static final class Ref<T> extends WeakReference<T> {
        private final int hash;

        Ref(T referent, ReferenceQueue<T> queue) {
            super(referent, queue);
            hash = System.identityHashCode(referent);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Ref<?> that)) return false;
            var mine = get();
            return mine != null && mine == that.get();
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private final Set<Ref<T>> refs = new HashSet<>();
    private final ReferenceQueue<T> queue = new ReferenceQueue<>();

    void add(T value) {
        expunge();
        refs.add(new Ref<>(value, queue));
    }

    boolean contains(T value) {
        expunge();
        return refs.contains(new Ref<>(value, null));
    }

    void remove(T value) {
        refs.remove(new Ref<>(value, null));
    }

    void clear() {
        refs.clear();
    }

    int size() {
        expunge();
        return refs.size();
    }

    private void expunge() {
        for (var gone = queue.poll(); gone != null; gone = queue.poll()) refs.remove(gone);
    }
}
