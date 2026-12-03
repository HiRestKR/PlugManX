package kr.hirest.plugman.core.model;

import kr.hirest.plugman.core.util.Copies;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Snapshot of one plugin. PAPER: required and optional are the server dependencies of the descriptor.
 */
public record PluginInfo(PluginId id, String version, PluginKind kind, PluginState state, boolean isProtected,
                         List<String> authors, String description, Path jar, Set<PluginId> required,
                         Set<PluginId> optional, Set<PluginId> loadBefore, Set<String> provides,
                         List<String> commands) {
    public PluginInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        authors = Copies.list(authors, "authors");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(jar, "jar");
        required = Copies.set(required, "required");
        optional = Copies.set(optional, "optional");
        loadBefore = Copies.set(loadBefore, "loadBefore");
        provides = Copies.set(provides, "provides");
        commands = Copies.list(commands, "commands");
    }
}
