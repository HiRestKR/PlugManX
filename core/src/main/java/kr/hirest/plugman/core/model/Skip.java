package kr.hirest.plugman.core.model;

import java.util.Objects;

/**
 * A plugin that was left out, and why.
 */
public record Skip(PluginId id, Reason reason) {
    public Skip {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(reason, "reason");
    }
}
