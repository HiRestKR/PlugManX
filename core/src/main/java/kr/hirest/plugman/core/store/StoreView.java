package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * The reads of the store that look only at the index snapshot, so that they never wait for a copy. Any thread.
 */
final class StoreView {
    private final Path jars;
    private final StoreIndex index;
    private final Map<PluginId, MessageKey> lastSkip;
    private final Function<Path, Optional<Path>> copyOrigin;
    private final RunningLinks links;

    /**
     * @param lastSkip   why the last capture of a plugin kept nothing
     * @param copyOrigin where the jar behind a copy for loading lies in plugins/
     */
    StoreView(Path jars, StoreIndex index, Map<PluginId, MessageKey> lastSkip,
              Function<Path, Optional<Path>> copyOrigin, RunningLinks links) {
        this.jars = jars;
        this.index = index;
        this.lastSkip = lastSkip;
        this.copyOrigin = copyOrigin;
        this.links = links;
    }

    /**
     * The stored copy of the jar the plugin was loaded from. A jar that was stored for an earlier instance does not count.
     */
    Optional<StoredJar> running(PluginId id) {
        var entry = index.snapshot().plugins().get(StoreIndex.key(id));
        return links.linked(id, entry) ? Optional.ofNullable(stored(id, entry.running())) : Optional.empty();
    }

    List<StoredJar> history(PluginId id) {
        var entry = index.snapshot().plugins().get(StoreIndex.key(id));
        if (entry == null) return List.of();
        return entry.history().stream().map(sha -> stored(id, sha)).filter(Objects::nonNull).toList();
    }

    /**
     * Why a rollback is not possible: only the cause, because the planner wraps it into {@code risk.no-rollback}.
     */
    Optional<Reason> missing(PluginId id) {
        var running = running(id);
        if (running.isEmpty()) return Optional.of(Reason.of(lastSkip.getOrDefault(id, MessageKey.REASON_NOT_CAPTURED)));
        try {
            if (Files.size(running.get().path()) == running.get().size()) return Optional.empty();
        } catch (IOException e) {
            // handled as damaged
        }
        return Optional.of(Reason.of(MessageKey.REASON_STORED_DAMAGED));
    }

    Path origin(PluginInfo info) {
        var jar = info.jar().toAbsolutePath().normalize();
        var copy = copyOrigin.apply(jar);
        if (copy.isPresent()) return copy.get();
        if (!jar.startsWith(jars)) return info.jar();
        var entry = index.snapshot().plugins().get(StoreIndex.key(info.id()));
        return entry == null || entry.origin() == null ? info.jar() : Path.of(entry.origin());
    }

    /**
     * @return null when the sha is not in the index
     */
    StoredJar stored(PluginId id, String sha) {
        var snapshot = index.snapshot();
        var meta = snapshot.jars().get(sha);
        if (meta == null) return null;
        var path = jars.resolve(sha + ".jar");
        var entry = snapshot.plugins().get(StoreIndex.key(id));
        return new StoredJar(id, meta.version(), sha, meta.size(), path, entry == null || entry.origin() == null ? path : Path.of(entry.origin()));
    }
}
