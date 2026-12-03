package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

/** For work after the operation it belongs to: nothing is timed. */
enum NoRecorder implements StepRecorder {
    INSTANCE;

    @Override
    public Scope enter(Step s, PluginId id) {
        return () -> {
        };
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        return () -> {
        };
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        return () -> {
        };
    }

    @Override
    public void async(Step s, PluginId id, long nanos) {
    }

    @Override
    public void clean(String what, int n) {
    }
}
