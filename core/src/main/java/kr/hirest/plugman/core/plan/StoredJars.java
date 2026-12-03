package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;

import java.nio.file.Path;
import java.util.Optional;

/**
 * What the planner needs to know about rollback copies; the jar store implements it. Any thread, no long blocking.
 */
public interface StoredJars {
    /**
     * The stored copy of the jar that runs now.
     */
    Optional<StoredInfo> running(PluginId id);

    /**
     * Why there is no usable stored copy of the running jar, or empty when there is one.
     */
    Optional<Reason> missing(PluginId id);

    /**
     * The file in the plugins folder that the running instance came from: the recorded path, or for an instance that runs
     * from the store the place it was copied from.
     */
    Path origin(PluginInfo info);
}
