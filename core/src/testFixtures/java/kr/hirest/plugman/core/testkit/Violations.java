package kr.hirest.plugman.core.testkit;

import java.util.ArrayList;
import java.util.List;

/**
 * Broken rules of the contract. They are thrown at once and remembered, because core may catch what it calls.
 */
public final class Violations {
    private final List<String> found = new ArrayList<>();

    AssertionError fail(String text) {
        synchronized (found) {
            found.add(text);
        }
        return new AssertionError(text);
    }

    public List<String> found() {
        synchronized (found) {
            return List.copyOf(found);
        }
    }
}
