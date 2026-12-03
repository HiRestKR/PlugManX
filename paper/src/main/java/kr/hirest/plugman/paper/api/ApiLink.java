package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.HandedState;
import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.state.StateVault;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * What the public API asks of the running core: whether an operation runs, and what the previous instance of a plugin saved.
 * It holds core objects only, never a plugin or a value of one. Installed by the runtime when core starts, removed after core
 * has ended, because the last steps of an operation (loads, the post event) still run while PlugManX is being disabled.
 */
public final class ApiLink implements PlugManBridge.Backend {
    private final StateVault vault;
    private final BooleanSupplier busy;
    private final BooleanSupplier mainThread;

    /**
     * @param busy       true while an operation holds the slot, any thread
     * @param mainThread true on the server's main thread, any thread
     */
    public ApiLink(StateVault vault, BooleanSupplier busy, BooleanSupplier mainThread) {
        this.vault = Objects.requireNonNull(vault, "vault");
        this.busy = Objects.requireNonNull(busy, "busy");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
    }

    @Override
    public boolean operationRunning() {
        return busy.getAsBoolean();
    }

    @Override
    public boolean onMainThread() {
        return mainThread.getAsBoolean();
    }

    @Override
    public Optional<HandedState> handedState(Plugin self) {
        return vault.reader(new PluginId(self.getName())).map(HandedView::new);
    }
}
