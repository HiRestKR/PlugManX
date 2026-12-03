package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.StoredInfo;
import kr.hirest.plugman.core.plan.StoredJars;
import kr.hirest.plugman.core.platform.Platform;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The facts of the store with one reason the store cannot know: a plugin whose jar was changed after it was loaded and
 * before PlugManX started was never recorded, and to the store that looks like "not captured yet". Any thread.
 */
final class ReplacedJars implements StoredJars {
    private final StoredJars facts;
    private final Platform platform;
    private final Map<PluginId, Instant> replaced = new ConcurrentHashMap<>();

    ReplacedJars(StoredJars facts, Platform platform) {
        this.facts = facts;
        this.platform = platform;
    }

    /**
     * Holds for the instance that runs now; a later load ends it.
     */
    void add(PluginId id) {
        replaced.put(id, platform.loadedAt(id));
    }

    private boolean isReplaced(PluginId id) {
        var loaded = replaced.get(id);
        if (loaded == null) return false;
        try {
            if (loaded.equals(platform.loadedAt(id))) return true;
        } catch (NoSuchElementException e) {
            // not listed any more
        }
        replaced.remove(id, loaded);
        return false;
    }

    @Override
    public Optional<StoredInfo> running(PluginId id) {
        return facts.running(id);
    }

    @Override
    public Optional<Reason> missing(PluginId id) {
        return facts.missing(id).map(why -> isReplaced(id) ? Reason.of(MessageKey.REASON_CHANGED_SINCE_LOAD) : why);
    }

    @Override
    public Path origin(PluginInfo info) {
        return facts.origin(info);
    }
}
