package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.state.StateVault;

import java.util.List;
import java.util.Map;

/**
 * What an operation needs from the state vault. Main thread only. {@link #close} is called in a finally on every path
 * after {@link #open}; the vault ignores a second call.
 */
public interface StateSession {
    /**
     * @param membersWithRunningVersion the plugins whose state is taken, with the version that runs now
     */
    void open(String opId, Map<PluginId, String> membersWithRunningVersion);

    StateVault.Writer writer(PluginId id);

    /**
     * After the last {@code collectState}.
     */
    void seal();

    /**
     * The old jar of this plugin is being restored.
     */
    void rolledBack(PluginId id);

    /**
     * A keeper threw: what it saved is dropped.
     */
    void drop(PluginId id);

    /**
     * @return what could not be handed over, to go into the residues of the result
     */
    List<Reason> close(String opId);

    /**
     * Shutdown or crash: forget everything at once.
     */
    void discard();
}
