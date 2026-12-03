package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginInfo;

import java.nio.file.Path;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;

/**
 * Finds plugins that really use classes of another one. May be called from any thread; the work runs async.
 */
public interface Linkage {
    /**
     * Direct users of the target among the candidates.
     *
     * @param runningJar the jar the running target was loaded from, or a stored copy of it
     */
    CompletableFuture<LinkReport> users(PluginInfo target, Path runningJar, Collection<PluginInfo> candidates);
}
