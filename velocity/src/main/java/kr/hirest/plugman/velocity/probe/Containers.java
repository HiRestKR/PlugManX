package kr.hirest.plugman.velocity.probe;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads the contents of the JDK collections that can be read without running anyone else's code. Only the exact classes
 * of the list are read, each through its own iterator, which calls neither {@code hashCode}, {@code equals}, a comparator
 * nor a lock. A subclass is never read (it may override anything), nor is a {@code WeakHashMap} (reading it expunges
 * entries, which is a write), nor the {@code Collections.synchronized*} and {@code unmodifiable*} wrappers (they would
 * ask the collection they wrap). Any {@code RuntimeException} from an iterator means the collection changed under it.
 */
final class Containers {
    /** What the reader hands its findings to. */
    interface Sink {
        /** The number of the reference label made of {@code text}; {@code arg} may be null. */
        int label(HolderText text, Object arg);

        /** @return false when the walk wants no more */
        boolean take(Object child, int label);
    }

    enum Outcome {
        DONE,
        /** The sink wanted no more. */
        STOPPED,
        /** The element cap was reached. */
        CAPPED,
        /** The collection changed while it was read. */
        MODIFIED
    }

    private static final Set<Class<?>> LISTED = Set.of(
        ArrayList.class, LinkedList.class, ArrayDeque.class, PriorityQueue.class, HashSet.class, LinkedHashSet.class, TreeSet.class,
        HashMap.class, LinkedHashMap.class, TreeMap.class, IdentityHashMap.class, EnumMap.class,
        ConcurrentHashMap.class, ConcurrentHashMap.KeySetView.class, ConcurrentSkipListMap.class, ConcurrentSkipListSet.class,
        ConcurrentLinkedQueue.class, ConcurrentLinkedDeque.class, CopyOnWriteArrayList.class, CopyOnWriteArraySet.class,
        List.of().getClass(), List.of(1).getClass(), Set.of().getClass(), Set.of(1).getClass(), Map.of().getClass(), Map.of(1, 1).getClass(),
        Arrays.asList(1).getClass(), Collections.emptyList().getClass(), Collections.singletonList(1).getClass(),
        Collections.emptyMap().getClass(), Collections.singletonMap(1, 1).getClass(), Collections.emptySet().getClass(),
        Collections.singleton(1).getClass(), Optional.class, AtomicReference.class);

    private Containers() {
    }

    static boolean listed(Class<?> type) {
        return LISTED.contains(type);
    }

    /** Hands the contents of an object of a listed class to the sink. */
    static Outcome expand(Object container, Sink sink, int cap) {
        if (container instanceof Optional<?> optional) return single(optional.orElse(null), sink.label(HolderText.EDGE_OPTIONAL, null), sink);
        if (container instanceof AtomicReference<?> reference) return single(reference.get(), sink.label(HolderText.EDGE_ATOMIC, null), sink);
        var kind = container.getClass().getSimpleName();
        if (container instanceof Map<?, ?> map) return entries(map, sink, cap, sink.label(HolderText.EDGE_KEY, kind), sink.label(HolderText.EDGE_VALUE, kind));
        return elements((Collection<?>) container, sink, cap, sink.label(HolderText.EDGE_ELEMENT, kind));
    }

    private static Outcome single(Object value, int label, Sink sink) {
        return value == null || sink.take(value, label) ? Outcome.DONE : Outcome.STOPPED;
    }

    private static Outcome entries(Map<?, ?> map, Sink sink, int cap, int keys, int values) {
        Iterator<? extends Map.Entry<?, ?>> iterator;
        try {
            iterator = map.entrySet().iterator();
        } catch (RuntimeException changed) {
            return Outcome.MODIFIED;
        }
        for (var count = 0; ; count++) {
            Object key;
            Object value;
            try {
                if (!iterator.hasNext()) return Outcome.DONE;
                var entry = iterator.next();
                key = entry.getKey();
                value = entry.getValue();
            } catch (RuntimeException changed) {
                return Outcome.MODIFIED;
            }
            if (count >= cap) return Outcome.CAPPED;
            if (!sink.take(key, keys) || !sink.take(value, values)) return Outcome.STOPPED;
        }
    }

    private static Outcome elements(Collection<?> collection, Sink sink, int cap, int label) {
        Iterator<?> iterator;
        try {
            iterator = collection.iterator();
        } catch (RuntimeException changed) {
            return Outcome.MODIFIED;
        }
        for (var count = 0; ; count++) {
            Object element;
            try {
                if (!iterator.hasNext()) return Outcome.DONE;
                element = iterator.next();
            } catch (RuntimeException changed) {
                return Outcome.MODIFIED;
            }
            if (count >= cap) return Outcome.CAPPED;
            if (!sink.take(element, label)) return Outcome.STOPPED;
        }
    }
}
