package kr.hirest.plugman.paper.inspect;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;

/**
 * Which classes of a jar can run when execution starts at some classes. Works per class, not per method: a class counts
 * with all its methods (and its lambdas) as soon as another reachable class names it, and so do the in-jar subtypes of
 * a reachable class and its supertypes. Inside the jar that can only over-report. A class that the jar does not hold (a
 * library of the plugin loader, which is not read) is not followed, so what only such a class does is not found.
 */
final class Reach {
    private final Map<String, ClassFacts> classes;
    private final Map<String, List<String>> subtypes = new HashMap<>();

    Reach(Map<String, ClassFacts> classes) {
        this.classes = classes;
        classes.forEach((name, facts) -> {
            for (var type : facts.supers()) {
                if (classes.containsKey(type)) subtypes.computeIfAbsent(type, key -> new ArrayList<>()).add(name);
            }
        });
    }

    /**
     * @param roots internal names; those that are not in the jar are ignored
     * @return the internal names of the reachable classes, the roots included
     */
    Set<String> from(Collection<String> roots) {
        return from(roots, true);
    }

    /** Only what a reachable class names: without the subtypes that nobody is known to make. */
    Set<String> named(Collection<String> roots) {
        return from(roots, false);
    }

    private Set<String> from(Collection<String> roots, boolean withSubtypes) {
        var seen = new HashSet<String>();
        var queue = new ArrayDeque<String>();
        for (var root : roots) {
            if (classes.containsKey(root) && seen.add(root)) queue.add(root);
        }
        while (!queue.isEmpty()) {
            var facts = classes.get(queue.poll());
            for (var next : facts.refs()) {
                if (classes.containsKey(next) && seen.add(next)) queue.add(next);
            }
            if (!withSubtypes) continue;
            for (var next : subtypes.getOrDefault(facts.name(), List.of())) {
                if (seen.add(next)) queue.add(next);
            }
        }
        return seen;
    }
}
