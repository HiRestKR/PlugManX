package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.JarInspector;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Which jar in plugins/ an update displaces. Off the main thread (it reads jars).
 */
final class Origins {
    private final Path plugins;
    private final JarInspector inspector;

    Origins(Path plugins, JarInspector inspector) {
        this.plugins = plugins;
        this.inspector = inspector;
    }

    /**
     * The jar that the running instance was loaded from. When that is gone (an update stayed after a rollback under another
     * name) or the plugin does not run: the jar of the new name when it holds the plugin, else the one jar in plugins/ that
     * holds it, else null.
     *
     * @param to where the update will lie
     * @throws FileAlreadyExistsException the running jar is an existing file outside plugins/: the update would leave two jars
     */
    Path displaced(PluginId id, Path loadedFrom, Path to) throws IOException {
        if (loadedFrom != null) {
            var given = loadedFrom.toAbsolutePath().normalize();
            if (Files.exists(given, LinkOption.NOFOLLOW_LINKS)) {
                if (!inPlugins(given)) throw new FileAlreadyExistsException(given.toString(), null, id.name() + " runs from a file outside plugins/");
                return given;
            }
        }
        if (holds(to, id)) return to;
        try (var files = Files.newDirectoryStream(plugins, "*.jar")) {
            Path only = null;
            for (var file : files) {
                if (!holds(file, id)) continue;
                if (only != null) return null;
                only = file.toAbsolutePath().normalize();
            }
            return only;
        }
    }

    private boolean inPlugins(Path file) {
        var parent = file.getParent();
        if (plugins.equals(parent)) return true;
        try {
            return parent != null && parent.toRealPath().equals(plugins.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }

    private boolean holds(Path file, PluginId id) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            return id.equals(inspector.descriptor(file).id());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
