package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.op.StateSession;
import kr.hirest.plugman.core.state.StateVault;

import java.util.List;
import java.util.Map;

/**
 * The state vault as an operation sees it.
 */
record VaultSession(StateVault vault) implements StateSession {
    @Override
    public void open(String opId, Map<PluginId, String> membersWithRunningVersion) {
        vault.open(opId, membersWithRunningVersion);
    }

    @Override
    public StateVault.Writer writer(PluginId id) {
        return vault.writer(id);
    }

    @Override
    public void seal() {
        vault.seal();
    }

    @Override
    public void rolledBack(PluginId id) {
        vault.rolledBack(id);
    }

    @Override
    public void drop(PluginId id) {
        vault.drop(id);
    }

    @Override
    public List<Reason> close(String opId) {
        return vault.close(opId);
    }

    @Override
    public void discard() {
        vault.discard();
    }
}
