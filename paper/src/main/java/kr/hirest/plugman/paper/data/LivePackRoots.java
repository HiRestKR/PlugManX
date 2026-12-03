package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.paper.check.PackInternals;
import net.minecraft.server.MinecraftServer;

import java.nio.file.FileSystem;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** The file systems under the packs of the running server: those in use, and those it may open next. Main thread. */
final class LivePackRoots implements PackFiles.Roots {
    private final PackInternals internals;

    LivePackRoots(PackInternals internals) {
        this.internals = Objects.requireNonNull(internals, "internals");
    }

    @Override
    public Optional<Set<FileSystem>> inUse() {
        if (!internals.complete()) return Optional.empty();
        var server = MinecraftServer.getServer();
        Set<FileSystem> out = Collections.newSetFromMap(new IdentityHashMap<>());
        server.getResourceManager().listPacks().forEach(pack -> internals.root(pack).map(Path::getFileSystem).ifPresent(out::add));
        for (var pack : server.getPackRepository().getAvailablePacks()) {
            try (var metadata = pack.openMetadata()) {
                internals.root(metadata).map(Path::getFileSystem).ifPresent(out::add);
            }
        }
        return Optional.of(out);
    }
}
