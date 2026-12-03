package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.util.Copies;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * What a load did.
 */
public record LoadedPlugin(PluginId id, Path jar, List<FeatureFinding> notApplied, List<CleanCount> displaced) {
    public LoadedPlugin {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(jar, "jar");
        notApplied = Copies.list(notApplied, "notApplied");
        displaced = Copies.list(displaced, "displaced");
    }
}
