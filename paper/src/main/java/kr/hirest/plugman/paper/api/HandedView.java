package kr.hirest.plugman.paper.api;

import bukkit.com.rylinaux.plugman.api.HandedState;
import kr.hirest.plugman.core.state.StateVault;

import java.util.Optional;
import java.util.Set;

/**
 * The reader of the vault as the public API shows it. A plugin may keep it past the operation; the vault then reads empty.
 */
final class HandedView implements HandedState {
    private final StateVault.Reader reader;

    HandedView(StateVault.Reader reader) {
        this.reader = reader;
    }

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
