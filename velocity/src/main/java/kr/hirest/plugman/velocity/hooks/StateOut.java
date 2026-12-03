package kr.hirest.plugman.velocity.hooks;

import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.velocity.api.StateWriter;

import java.util.Objects;

/**
 * The writer of one plugin as the public API shows it. It is made from the core writer of the plugin whose keeper runs, so a
 * keeper can only write for its own plugin, and it is closed when the keeper's time is over. A rejected value reaches the
 * keeper as the {@link IllegalArgumentException} that core throws, and core has noted it for the report already.
 */
final class StateOut implements StateWriter {
    private volatile StateVault.Writer writer;

    StateOut(StateVault.Writer writer) {
        this.writer = Objects.requireNonNull(writer, "writer");
    }

    @Override
    public void put(String key, Object value) {
        var open = writer;
        if (open == null) throw new IllegalStateException("the time to save state is over");
        open.put(key, value);
    }

    void close() {
        writer = null;
    }
}
