package kr.hirest.plugman.velocity.clean;

import java.util.Arrays;
import java.util.List;

/** The live platform threads, listed without reading their stacks (no safepoint pause for every thread of the proxy). */
final class Threads {
    private Threads() {
    }

    static List<Thread> all() {
        var root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) root = root.getParent();
        var buffer = new Thread[root.activeCount() + 64];
        int count;
        while ((count = root.enumerate(buffer, true)) >= buffer.length) buffer = new Thread[buffer.length * 2];
        return List.of(Arrays.copyOf(buffer, count));
    }
}
