package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.config.ConfigSnapshot;
import kr.hirest.plugman.core.config.ConfigState;
import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A config that the test sets. Starts unblocked at generation 1, with the bundled values and only packetevents ignored.
 */
public final class FakeConfigState implements ConfigState {
    private static final ConfigValues BUNDLED = new ConfigValues(Set.of(new PluginId("packetevents")), DependentsMode.LINKED,
        true, true, false, new ConfigValues.JarStore(2048, 200, 2), new ConfigValues.Reports(200, 30),
        new ConfigValues.UpdateCheck(Set.of(), Map.of()));

    private volatile ConfigSnapshot snapshot = new ConfigSnapshot(BUNDLED, 1, Optional.empty());

    @Override
    public ConfigSnapshot snapshot() {
        return snapshot;
    }

    /**
     * Blocks every operation; null lets them run again.
     */
    public synchronized FakeConfigState block(Reason reason) {
        snapshot = new ConfigSnapshot(snapshot.values(), snapshot.generation(), Optional.ofNullable(reason));
        return this;
    }

    /**
     * What a successful reload of the config does, with the same values.
     */
    public FakeConfigState reloaded() {
        return reloaded(snapshot.values());
    }

    public synchronized FakeConfigState reloaded(ConfigValues values) {
        snapshot = new ConfigSnapshot(values, snapshot.generation() + 1, Optional.empty());
        return this;
    }
}
