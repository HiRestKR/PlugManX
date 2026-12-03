package kr.hirest.plugman.core.model;

import java.util.Objects;

/**
 * One feature found in the jar of a plugin, with the place it was found at. The inspector names the plugin as the
 * descriptor of the jar does.
 */
public record FeatureFinding(PluginId plugin, Feature feature, Support support, String evidence) {
    public FeatureFinding {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(feature, "feature");
        Objects.requireNonNull(support, "support");
        Objects.requireNonNull(evidence, "evidence");
    }
}
