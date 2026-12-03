package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.util.Copies;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * What an unload or disable did. The old class loaders are held weakly only.
 * Dropping an entry that was already disabled gives a ticket without loaders.
 */
public record UnloadTicket(PluginId id, String version, Path jar, List<WeakReference<ClassLoader>> loaders,
                           List<CleanCount> cleaned, List<String> residues) {
    public UnloadTicket {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(jar, "jar");
        loaders = Copies.list(loaders, "loaders");
        cleaned = Copies.list(cleaned, "cleaned");
        residues = Copies.list(residues, "residues");
    }
}
