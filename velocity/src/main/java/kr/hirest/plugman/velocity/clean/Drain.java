package kr.hirest.plugman.velocity.clean;

import kr.hirest.plugman.core.model.MessageKey;

import java.time.Duration;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Gives handlers that are still running in the target a moment to end: a fixed wait (300 ms, one second for a plugin that
 * handles events of the login path), then one sample. The threads are listed without their stacks, and the stack is read
 * only of a candidate: a thread of any plugin's executor (a handler that is not the first of its chain runs inline on the
 * thread of the first plugin's executor), a thread whose name contains the plugin id, a thread whose
 * context class loader or class is the target's. A candidate is reported when one of its frames is a class that only the
 * target has, so a library that several plugins ship under the same name never points at the wrong plugin. A handler that
 * runs on a netty thread without any hint of the plugin is not seen (limit). A thread that cannot be asked is recorded and the
 * sample goes on. A thread that is still inside plugin code is a
 * residue, never a failure. Engine thread; blocks for the wait.
 */
public final class Drain {
    private static final Duration FIXED = Duration.ofMillis(300);
    private static final Duration LOGIN_PATH = Duration.ofSeconds(1);
    private static final String OWN_THREADS = "PlugManX-";
    private static final String LAMBDA = "$$Lambda";
    private static final String EXECUTOR = " - Task Executor";

    private final Duration fixed;
    private final Duration loginPath;
    private volatile int sampled;

    public Drain() {
        this(FIXED, LOGIN_PATH);
    }

    public Drain(Duration fixed, Duration loginPath) {
        this.fixed = fixed;
        this.loginPath = loginPath;
    }

    /** How many threads the last {@link #await} took a stack of. */
    public int lastSampled() {
        return sampled;
    }

    /** The class names of {@code target} that no list of {@code others} has. */
    public static Set<String> uniqueNames(Collection<String> target, Collection<? extends Collection<String>> others) {
        var shared = new HashSet<String>();
        for (var other : others) shared.addAll(other);
        var unique = new LinkedHashSet<>(target);
        unique.removeAll(shared);
        return unique;
    }

    /**
     * @param uniqueNames see {@link #uniqueNames}; nothing is sampled when it is empty
     * @param loginPath   whether the plugin handles events of the login path (the longer wait)
     * @return how many threads are inside the target's code
     */
    public int await(CleanTarget target, Set<String> uniqueNames, boolean loginPath, CleanLog log) {
        var wait = (loginPath ? this.loginPath : fixed).toMillis();
        log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> Thread.sleep(wait));
        sampled = 0;
        if (uniqueNames.isEmpty()) return 0;
        var found = new int[2];
        log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> {
            var prefix = target.container().getDescription().getName().orElse(target.id()) + " - Task Executor";
            var id = target.id().toLowerCase(Locale.ROOT);
            var current = Thread.currentThread();
            for (var thread : Threads.all()) {
                if (thread == current || thread.getName().startsWith(OWN_THREADS) || isSystem(thread)) continue;
                log.guard(MessageKey.CLEAN_IN_FLIGHT_HANDLERS, () -> {
                    if (!candidate(thread, target, prefix, id)) return;
                    found[1]++;
                    for (var frame : thread.getStackTrace()) {
                        if (!uniqueNames.contains(plain(frame.getClassName()))) continue;
                        found[0]++;
                        log.residue(MessageKey.RESIDUE_THREAD, thread.getName(), frame.getClassName() + "." + frame.getMethodName());
                        break;
                    }
                });
            }
        });
        sampled = found[1];
        return found[0];
    }

    /** Whether the thread's name, context class loader or class points at the target. */
    private static boolean candidate(Thread thread, CleanTarget target, String executorPrefix, String id) {
        var name = thread.getName();
        if (name.startsWith(executorPrefix) || name.contains(EXECUTOR) || name.toLowerCase(Locale.ROOT).contains(id)) return true;
        if (CleanTarget.ownedBy(target.loader(), thread)) return true;
        for (var loader = thread.getContextClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader == target.loader()) return true;
        }
        return false;
    }

    private static boolean isSystem(Thread thread) {
        var group = thread.getThreadGroup();
        return group != null && group.getName().equals("system");
    }

    /** A lambda's class name without the {@code $$Lambda...} suffix, which is the class that defines it. */
    private static String plain(String className) {
        var lambda = className.indexOf(LAMBDA);
        return lambda < 0 ? className : className.substring(0, lambda);
    }
}
