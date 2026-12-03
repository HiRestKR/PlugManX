package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.StateWriter;
import kr.hirest.plugman.core.state.StateVault;

/**
 * The writer of one plugin as the public API shows it. It is made from the core writer of the plugin whose keeper runs, so a
 * keeper can only write for its own plugin. A rejected value reaches the keeper as the {@link IllegalArgumentException} that
 * core throws, and core has noted it for the report already.
 */
public final class StateOut implements StateWriter {
    private final StateVault.Writer writer;

    public StateOut(StateVault.Writer writer) {
        this.writer = writer;
    }

    @Override
    public void put(String key, Object value) {
        writer.put(key, value);
    }
}
