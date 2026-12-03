package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;

/**
 * Takes the times of an operation, and the few counts that no ticket carries. Use {@link PluginId#OPERATION} where a step belongs to no single plugin.
 */
public interface StepRecorder {
    Scope enter(Step s, PluginId id);

    /**
     * Code of the plugin itself. The scope is subtracted from the enclosing one.
     */
    Scope pluginCode(Step s, PluginId id);

    /**
     * Time in which the engine only waits, for a thread or for an event loop. Subtracted from the enclosing scope and no
     * part of PlugManX's own time; it is the {@code waitNanos} of the timing.
     */
    Scope waiting(Step s, PluginId id);

    /**
     * Any thread.
     */
    void async(Step s, PluginId id, long nanos);

    /**
     * Only for what a failed load cleaned. Everything else is counted in {@link UnloadTicket#cleaned()},
     * {@link LoadedPlugin#displaced()}, {@link FinishReport#cleaned()} and the list of {@link Engine#dataReload}. Core
     * adds up both sources, so no count may appear in both.
     *
     * @param what a key under {@code clean.*} of the messages
     */
    void clean(String what, int n);
}
