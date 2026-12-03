package kr.hirest.plugman.core.model;

import java.util.Locale;
import java.util.Objects;

/**
 * Name of a plugin as the server knows it (Velocity: the plugin id). Two ids that differ only in case are equal.
 */
public record PluginId(String name) {
    /**
     * Stands for the operation as a whole where a step belongs to no single plugin (FINISH, DATA). No plugin can have this name,
     * and it is never shown: user text leaves the plugin out.
     */
    public static final PluginId OPERATION = new PluginId("*");

    public PluginId {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) throw new IllegalArgumentException("plugin name is blank");
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PluginId id && key().equals(id.key());
    }

    @Override
    public int hashCode() {
        return key().hashCode();
    }

    @Override
    public String toString() {
        return name;
    }

    private String key() {
        return name.toLowerCase(Locale.ROOT);
    }
}
