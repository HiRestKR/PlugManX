package kr.hirest.plugman.paper.check;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ReloadableServerResources;
import net.minecraft.server.packs.OverlayedPackResources;
import net.minecraft.server.packs.PackMetadataResources;
import net.minecraft.server.packs.PathPackResources;

import java.lang.invoke.VarHandle;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where a data pack reads its files, and what a data reload made. Optional: without it, the file systems of old bundled
 * packs are never closed, and two steps of a reload that failed late are not repeated. Any thread.
 */
public final class PackInternals {
    private static final String PATH_PACK = "net.minecraft.server.packs.PathPackResources";
    private static final String SERVER = "net.minecraft.server.MinecraftServer";
    private static final String RESOURCES = "net.minecraft.server.MinecraftServer$ReloadableResources";
    private static final String OVERLAYED = "net.minecraft.server.packs.OverlayedPackResources";

    private final VarHandle root;
    private final VarHandle primary;
    private final VarHandle resources;
    private final VarHandle managers;

    PackInternals(Handles h) {
        root = h.field(PATH_PACK, "root", false);
        primary = h.field(OVERLAYED, "primaryPackMetadataResources", false);
        resources = h.field(SERVER, "resources", false);
        managers = h.field(RESOURCES, "managers", false);
    }

    public boolean complete() {
        return root != null && primary != null;
    }

    /** What the last data reload made; empty when this server hides it. */
    public Optional<ReloadableServerResources> managers(MinecraftServer server) {
        if (resources == null || managers == null) return Optional.empty();
        return Optional.ofNullable((ReloadableServerResources) managers.get(resources.get(server)));
    }

    /** The folder of the pack; empty for a pack that is not read through a path. */
    public Optional<Path> root(PackMetadataResources pack) {
        var first = pack instanceof OverlayedPackResources ? Handles.need(primary, OVERLAYED + "#primaryPackMetadataResources").get(pack) : pack;
        if (!(first instanceof PathPackResources path)) return Optional.empty();
        return Optional.of((Path) Handles.need(root, PATH_PACK + "#root").get(path));
    }
}
