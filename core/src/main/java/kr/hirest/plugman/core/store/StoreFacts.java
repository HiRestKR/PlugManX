package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.StoredInfo;
import kr.hirest.plugman.core.plan.StoredJars;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * What the planner may know about rollback copies (contract K18): the reads of a {@link JarStore} that look only at its
 * index. Any thread, never waits for a copy.
 */
public final class StoreFacts implements StoredJars {
    private final JarStore store;

    public StoreFacts(JarStore store) {
        this.store = Objects.requireNonNull(store, "store");
    }

    @Override
    public Optional<StoredInfo> running(PluginId id) {
        return store.running(id).map(jar -> new StoredInfo(jar.sha256(), jar.origin()));
    }

    @Override
    public Optional<Reason> missing(PluginId id) {
        return store.missing(id);
    }

    @Override
    public Path origin(PluginInfo info) {
        return store.origin(info);
    }
}
