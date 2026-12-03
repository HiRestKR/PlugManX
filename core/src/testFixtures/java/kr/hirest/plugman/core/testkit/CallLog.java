package kr.hirest.plugman.core.testkit;

import java.util.ArrayList;
import java.util.List;

/**
 * What core called, in order. Lines look like {@code unload A}, {@code load A 1.1}, {@code finish}.
 */
public final class CallLog {
    private final List<String> lines = new ArrayList<>();

    void add(String line) {
        synchronized (lines) {
            lines.add(line);
        }
    }

    public List<String> lines() {
        synchronized (lines) {
            return List.copyOf(lines);
        }
    }

    /**
     * Only lines whose first word is one of these.
     */
    public List<String> lines(String... calls) {
        var wanted = List.of(calls);
        return lines().stream().filter(line -> wanted.contains(line.split(" ", 2)[0])).toList();
    }

    public void clear() {
        synchronized (lines) {
            lines.clear();
        }
    }
}
