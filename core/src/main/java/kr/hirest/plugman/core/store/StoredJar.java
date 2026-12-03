package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.PluginId;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A jar in the store. The file is {@code jars/<sha256>.jar}; its content is only trusted after {@link JarStore#verify}.
 *
 * @param version empty for a jar that was kept without ever being a running one
 * @param origin  where the plugin's jar lay in plugins/ when it was captured; the store file itself when that is unknown
 */
public record StoredJar(PluginId id, String version, String sha256, long size, Path path, Path origin) {
    public StoredJar {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(origin, "origin");
    }
}
