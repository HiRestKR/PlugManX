package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Counts the open scopes of step DATA; anything else is wrong here. */
final class OpenScopes implements StepRecorder {
    int open;

    @Override
    public Scope enter(Step s, PluginId id) {
        assertEquals(Step.DATA, s);
        assertEquals(PluginId.OPERATION, id);
        open++;
        return () -> open--;
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void async(Step s, PluginId id, long nanos) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void clean(String what, int n) {
        throw new UnsupportedOperationException("K6");
    }
}
