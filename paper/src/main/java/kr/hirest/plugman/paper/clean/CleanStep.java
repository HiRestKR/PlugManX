package kr.hirest.plugman.paper.clean;

/**
 * One named part of an unload. It must be idempotent and find what it removes by identity only. A step reports what
 * it did through the {@link CleanRun}, counting item by item, so that a step that fails half way still reports what it
 * did; plugin code that a step calls (close handlers, removal callbacks, goal stops) is guarded per item, never per step.
 * Which steps run before the plugin is disabled is said in the Javadoc of each step; none may run after the loaders
 * of the target are closed. The {@link Cleaner} records what a step throws.
 */
public interface CleanStep {
    /** Short stable name, used in failures. */
    String name();

    /**
     * True when a failure forbids loading the same name again (steps 7, 12, 13, 14 of the design): the engine then
     * stops with a clean error instead of a load that the server would refuse.
     */
    default boolean fatal() {
        return false;
    }

    void run(CleanRun run) throws Exception;
}
