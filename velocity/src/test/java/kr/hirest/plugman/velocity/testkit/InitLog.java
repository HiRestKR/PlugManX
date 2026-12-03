package kr.hirest.plugman.velocity.testkit;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Written by the static initialiser of the test plugins' driver class: one entry per class that was initialised. */
public final class InitLog {
    private static final List<String> ENTRIES = new CopyOnWriteArrayList<>();

    private InitLog() {
    }

    public static void record(String entry) {
        ENTRIES.add(entry);
    }

    public static List<String> entries() {
        return List.copyOf(ENTRIES);
    }

    public static void clear() {
        ENTRIES.clear();
    }
}
