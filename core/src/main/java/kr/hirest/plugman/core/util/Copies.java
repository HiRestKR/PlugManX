package kr.hirest.plugman.core.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable copies that keep the iteration order of the source, unlike {@code Set.copyOf} and {@code Map.copyOf}.
 * Fingerprints and reports depend on that order. Null elements are rejected.
 */
public final class Copies {
    private Copies() {
    }

    public static <T> List<T> list(Collection<? extends T> source, String name) {
        var copy = new ArrayList<T>(Objects.requireNonNull(source, name));
        for (var element : copy) Objects.requireNonNull(element, name);
        return Collections.unmodifiableList(copy);
    }

    public static <T> Set<T> set(Collection<? extends T> source, String name) {
        var copy = new LinkedHashSet<T>(Objects.requireNonNull(source, name));
        for (var element : copy) Objects.requireNonNull(element, name);
        return Collections.unmodifiableSet(copy);
    }

    public static <K, V> Map<K, V> map(Map<? extends K, ? extends V> source, String name) {
        var copy = new LinkedHashMap<K, V>(Objects.requireNonNull(source, name));
        copy.forEach((key, value) -> {
            Objects.requireNonNull(key, name);
            Objects.requireNonNull(value, name);
        });
        return Collections.unmodifiableMap(copy);
    }
}
