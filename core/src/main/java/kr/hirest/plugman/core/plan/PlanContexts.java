package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Plan;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The context of every plan that is still in use, by the plan object itself: two plans that are equal, or share a
 * fingerprint, can come from different link reports. An entry goes when its plan is collected. Any thread.
 */
final class PlanContexts {
    private static final class Key extends WeakReference<Plan> {
        private final int hash;

        private Key(Plan plan, ReferenceQueue<Plan> queue) {
            super(plan, queue);
            hash = System.identityHashCode(plan);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            var plan = get();
            return plan != null && other instanceof Key key && key.refersTo(plan);
        }
    }

    private record Entry(Optional<PlanContext> context, boolean bundle) {
        private static final Entry NONE = new Entry(Optional.empty(), false);
    }

    private final Map<Key, Entry> entries = new HashMap<>();
    private final ReferenceQueue<Plan> collected = new ReferenceQueue<>();

    synchronized void put(Plan plan, PlanContext context) {
        purge();
        entries.put(new Key(plan, collected), new Entry(Optional.of(context), false));
    }

    /**
     * Remembers a plan that is one bundle already, with the context of the plan it was cut from.
     */
    synchronized void putBundle(Plan plan, PlanContext context) {
        purge();
        entries.put(new Key(plan, collected), new Entry(Optional.of(context), true));
    }

    synchronized boolean isBundle(Plan plan) {
        return entries.getOrDefault(new Key(plan, null), Entry.NONE).bundle();
    }

    synchronized Optional<PlanContext> of(Plan plan) {
        return entries.getOrDefault(new Key(plan, null), Entry.NONE).context();
    }

    private void purge() {
        for (Reference<? extends Plan> key; (key = collected.poll()) != null; ) entries.remove(key);
    }
}
