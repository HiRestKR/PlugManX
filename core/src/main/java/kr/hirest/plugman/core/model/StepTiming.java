package kr.hirest.plugman.core.model;

import java.util.Objects;

/**
 * Time of one step. Wait, lock and event loop time are 0 on Leaf and Paper.
 */
public record StepTiming(Step step, PluginId id, long mainNanos, long asyncNanos, long waitNanos, long lockNanos,
                         long eventLoopNanos, boolean pluginCode) {
    public StepTiming {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(id, "id");
    }
}
