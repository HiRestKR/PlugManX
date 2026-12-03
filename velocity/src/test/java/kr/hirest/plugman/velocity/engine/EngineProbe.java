package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.EventTask;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the test plugins of {@link EnginePlugins} call. The test says what happens at a point of a plugin; every call leaves
 * a line {@code id.point} in the trace. Public, because the plugins see it through the parent of their class loader.
 */
public final class EngineProbe {
    /** What a test does at a point of a plugin. */
    @FunctionalInterface
    public interface Hook {
        Object run(Object main) throws Exception;
    }

    private static final Map<String, Hook> HOOKS = new ConcurrentHashMap<>();
    private static final AtomicInteger ROUND = new AtomicInteger();
    private static final List<String> TRACE = new CopyOnWriteArrayList<>();

    private EngineProbe() {
    }

    /** Goes up with every reset: threads of a test plugin that see another number end. */
    public static int round() {
        return ROUND.get();
    }

    static void reset() {
        ROUND.incrementAndGet();
        HOOKS.clear();
        TRACE.clear();
    }

    static void at(String point, Hook hook) {
        HOOKS.put(point, hook);
    }

    static List<String> trace() {
        return List.copyOf(TRACE);
    }

    public static boolean has(String id, String point) {
        return HOOKS.containsKey(id + "." + point);
    }

    public static Object call(String id, String point, Object main) {
        TRACE.add(id + "." + point);
        var hook = HOOKS.get(id + "." + point);
        try {
            return hook == null ? null : hook.run(main);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static EventTask task(String id, String point, Object main) {
        return has(id, point) ? (EventTask) call(id, point, main) : null;
    }
}
