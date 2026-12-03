package kr.hirest.plugman.velocity.probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The texts of the references a walk follows, by number, so that a million map entries share one label. Strings only.
 */
final class Labels {
    private final List<String> names = new ArrayList<>();
    private final Map<String, Integer> ids = new HashMap<>();

    int id(String text) {
        var known = ids.get(text);
        if (known != null) return known;
        names.add(text);
        ids.put(text, names.size() - 1);
        return names.size() - 1;
    }

    String name(int id) {
        return names.get(id);
    }
}
