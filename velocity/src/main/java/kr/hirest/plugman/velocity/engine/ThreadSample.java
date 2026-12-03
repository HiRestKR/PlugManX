package kr.hirest.plugman.velocity.engine;

import java.util.Set;

/**
 * Looks whether a thread is inside classes with the given names, one thread at a time, so that the proxy is never stopped as
 * a whole. Virtual threads cannot be listed and are not seen. Any thread.
 */
final class ThreadSample {
    private static final String OWN = "PlugManX-";
    private static final String LAMBDA = "$$Lambda";

    private ThreadSample() {
    }

    /** Whether any live platform thread has a frame of one of these classes. */
    static boolean inside(Set<String> names) {
        if (names.isEmpty()) return false;
        for (var thread : all()) {
            if (thread == Thread.currentThread() || thread.getName().startsWith(OWN)) continue;
            var group = thread.getThreadGroup();
            if (group == null || group.getName().equals("system")) continue;
            for (var frame : thread.getStackTrace()) {
                var name = frame.getClassName();
                var lambda = name.indexOf(LAMBDA);
                if (names.contains(lambda < 0 ? name : name.substring(0, lambda))) return true;
            }
        }
        return false;
    }

    /** The live platform threads. */
    static Thread[] all() {
        var group = Thread.currentThread().getThreadGroup();
        while (group.getParent() != null) group = group.getParent();
        for (var size = group.activeCount() + 32; ; size *= 2) {
            var threads = new Thread[size];
            var count = group.enumerate(threads, true);
            if (count < size) return java.util.Arrays.copyOf(threads, count);
        }
    }
}
