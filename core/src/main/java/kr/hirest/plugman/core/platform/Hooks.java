package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.state.StateVault;

import java.util.List;
import java.util.Optional;

/**
 * Calls into the public API. Main thread. These run foreign code: core logs an exception and goes on.
 */
public interface Hooks {
    /**
     * Why the plugin does not want to be unloaded now. Called by core only, never by an engine.
     */
    Optional<Reason> askUnload(PluginId id);

    void before(Op op, List<PluginId> ids, OpOptions o);

    void collectState(PluginId id, StateVault.Writer w);

    void after(Result r);
}
