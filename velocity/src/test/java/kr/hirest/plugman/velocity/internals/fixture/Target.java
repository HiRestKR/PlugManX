package kr.hirest.plugman.velocity.internals.fixture;

import java.util.HashMap;
import java.util.Map;

/** Stands in for a proxy class: a private final field, a private method, a private static field. */
public class Target {
    @SuppressWarnings("unused")
    private static Object hidden;
    @SuppressWarnings("unused")
    private final Map<String, String> table = new HashMap<>();

    public Target(String name) {
    }

    public void run(String name) {
    }

    @SuppressWarnings("unused")
    private int count(String name, int times) {
        return times;
    }
}
