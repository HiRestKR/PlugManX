package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.platform.Holder;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Finds threads that run code of the old plugin although their own class is not the plugin's, as {@code new Thread(task)}
 * does: the thread is a plain {@code java.lang.Thread} with the proxy's context loader, and only its stack shows whose
 * code runs on it. A frame counts when its class is one of the names of the plugin's jar and its class loader name, if it
 * has one, is the name of an old loader. Platform threads only: virtual threads are not listed by the thread groups and
 * stay a blind spot, as are frames that were optimised away. Threads whose class a plugin or library defined are skipped,
 * because {@code getStackTrace} may be overridden; the old plugin's own thread classes are found by the cheap probe.
 * Each stack is asked for on its own, paced by a {@link Pacer}. Off the main thread only.
 */
final class ThreadStacks {
    static final int MAX_HOLDERS = 20;

    private ThreadStacks() {
    }

    /**
     * @param certain true when no plugin of that name is loaded now, so the code is the old plugin's; false when a new
     *                instance may run the same classes
     * @param timeUp  true when the time of the whole deep probe is used up
     */
    static List<Holder> sample(Collection<Thread> threads, LoaderSet owned, JarNames names, boolean certain, Pacer pacer, BooleanSupplier timeUp) {
        var found = new ArrayList<Holder>();
        var loaderNames = owned.loaderNames();
        for (var thread : threads) {
            if (found.size() >= MAX_HOLDERS || timeUp.getAsBoolean() || !pacer.step()) break;
            if (thread == null || thread == Thread.currentThread() || thread.isVirtual() || !thread.isAlive()) continue;
            if (!Trust.server(thread.getClass())) continue;
            StackTraceElement[] frames;
            try {
                frames = thread.getStackTrace();
            } catch (RuntimeException gone) {
                continue;
            }
            for (var frame : frames) {
                if (!names.contains(frame.getClassName())) continue;
                var loaderName = frame.getClassLoaderName();
                if (loaderName != null && !loaderNames.contains(loaderName)) continue;
                found.add(HolderText.THREAD_STACK.holder(certain, Masking.safe(thread.getName()), frame.getClassName() + "." + frame.getMethodName()));
                break;
            }
        }
        return found;
    }
}
