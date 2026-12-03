package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.util.Copies;

import java.util.Objects;
import java.util.Set;

/**
 * What the descriptor and the main class of a jar say.
 */
public record JarDescriptor(PluginId id, String version, PluginKind kind, Set<PluginId> required, Set<PluginId> optional,
                            Set<PluginId> loadBefore, Set<String> provides, String mainClass, int classVersion) {
    public JarDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(kind, "kind");
        required = Copies.set(required, "required");
        optional = Copies.set(optional, "optional");
        loadBefore = Copies.set(loadBefore, "loadBefore");
        provides = Copies.set(provides, "provides");
        Objects.requireNonNull(mainClass, "mainClass");
    }
}
