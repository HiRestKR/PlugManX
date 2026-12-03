package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.JarDescriptor;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * One jar file in the plugins folder or the update folder, as the last scan saw it.
 *
 * @param modified last modification, in milliseconds since the epoch
 * @param problem  a REASON_* message: why the file cannot be loaded. Without a descriptor it is always set; with one it
 *                 means the file is a plugin that this server cannot run (class version).
 */
public record JarFileInfo(Path path, boolean update, long size, long modified, Optional<JarDescriptor> descriptor,
                          Optional<Reason> problem) {
    public JarFileInfo {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(problem, "problem");
        if (descriptor.isEmpty() && problem.isEmpty()) throw new IllegalArgumentException(path + ": no descriptor and no problem");
    }

    /**
     * File name, size and modification time: what the plan fingerprint keeps of this jar, wherever it lies.
     */
    JarStamp stamp() {
        return new JarStamp(fileName(), size, modified);
    }

    public String fileName() {
        return path.getFileName().toString();
    }

    /**
     * Name of the plugin in the file, when the descriptor could be read.
     */
    public Optional<PluginId> id() {
        return descriptor.map(JarDescriptor::id);
    }

    /**
     * A readable plugin that this server can run.
     */
    public boolean usable() {
        return descriptor.isPresent() && problem.isEmpty();
    }
}
