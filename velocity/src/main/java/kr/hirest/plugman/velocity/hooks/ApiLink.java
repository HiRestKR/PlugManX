package kr.hirest.plugman.velocity.hooks;

import com.velocitypowered.api.plugin.PluginManager;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.velocity.api.HandedState;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * What the public API asks of the running core: whether an operation runs, and what the previous instance of a plugin saved.
 * A plugin gets the values of its own id only: the one its class loader belongs to. Holds core objects and the proxy's plugin
 * manager, never a plugin or a value of one. Any thread.
 */
public final class ApiLink implements PlugManBridge.Backend {
    private final StateVault vault;
    private final BooleanSupplier busy;
    private final PluginManager plugins;
    private final LoadingPlugin loading;

    /** @param busy true while an operation holds the slot, any thread */
    public ApiLink(StateVault vault, BooleanSupplier busy, PluginManager plugins, LoadingPlugin loading) {
        this.vault = Objects.requireNonNull(vault, "vault");
        this.busy = Objects.requireNonNull(busy, "busy");
        this.plugins = Objects.requireNonNull(plugins, "plugins");
        this.loading = Objects.requireNonNull(loading, "loading");
    }

    @Override
    public boolean operationRunning() {
        return busy.getAsBoolean();
    }

    @Override
    public Optional<HandedState> handedState(Object self) {
        return idOf(self).flatMap(vault::reader).map(View::new);
    }

    private Optional<PluginId> idOf(Object self) {
        var container = plugins.fromInstance(self);
        if (container.isPresent()) return container.map(found -> new PluginId(found.getDescription().getId()));
        return loading.id(self.getClass().getClassLoader());
    }

    /** A plugin may keep it past the operation; the vault then reads empty. */
    private record View(StateVault.Reader reader) implements HandedState {
        @Override
        public String fromVersion() {
            return reader.fromVersion();
        }

        @Override
        public boolean afterRollback() {
            return reader.afterRollback();
        }

        @Override
        public Set<String> keys() {
            return reader.keys();
        }

        @Override
        public Optional<Object> get(String key) {
            return reader.get(key);
        }

        @Override
        public <T> Optional<T> get(String key, Class<T> type) {
            return reader.get(key, type);
        }
    }
}
