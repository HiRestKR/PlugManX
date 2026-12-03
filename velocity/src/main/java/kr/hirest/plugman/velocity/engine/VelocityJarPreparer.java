package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.platform.VelocityJarInspector;

import java.io.IOException;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.CRC32;
import java.util.zip.ZipFile;

/**
 * Checks what the jar alone decides (06-amendments B1): the checksum of every entry, the descriptor, the main class and its
 * class version. Then it makes the proxy's candidate and the plugin class loader, which opens the jar, so a later change of
 * the file on disk does not reach the load. Nothing is registered in the proxy and no class of the jar is loaded; names and
 * dependencies are the business of the planner and of the load. A problem closes the loader and is an
 * {@link EngineException} at PREPARE with INTACT left.
 */
final class VelocityJarPreparer {
    private static final int FIRST_CLASS_VERSION = 44;
    private static final String DESCRIPTOR = "velocity-plugin.json";

    private final PluginHandles plugins;
    private final Object javaLoader;
    private final EngineEnv env;
    private final JarInspector inspector = new VelocityJarInspector();

    VelocityJarPreparer(EngineEnv env, Object javaLoader) {
        plugins = env.internals().plugins();
        this.javaLoader = Objects.requireNonNull(javaLoader, "javaLoader");
        this.env = env;
    }

    /** Never on the engine thread: it reads the whole jar. */
    PreparedJar prepare(Path jar) throws EngineException {
        var id = new PluginId(jar.getFileName().toString());
        URLClassLoader loader = null;
        try {
            checksums(jar);
            var descriptor = inspector.descriptor(jar);
            id = descriptor.id();
            var newest = Runtime.version().feature() + FIRST_CLASS_VERSION;
            if (descriptor.classVersion() > newest) {
                throw new IOException(env.text().apply(Reason.of(MessageKey.REASON_CLASS_VERSION,
                    String.valueOf(descriptor.classVersion()), String.valueOf(newest))));
            }
            var candidate = plugins.loadCandidate(javaLoader, jar);
            if (!candidate.getId().equals(descriptor.id().name())) {
                throw new IOException(env.problem(EngineProblem.DIFFERENT_ID, candidate.getId(), descriptor.id().name()));
            }
            loader = plugins.newPluginLoader(jar.toUri().toURL());
            if (loader.findResource(DESCRIPTOR) == null) throw new IOException(env.problem(EngineProblem.UNREADABLE_DESCRIPTOR, DESCRIPTOR));
            return new VelocityPreparedJar(jar, descriptor, new VelocityPreparedJar.Contents(candidate, loader));
        } catch (Throwable thrown) {
            var message = thrown.getClass() == IOException.class && thrown.getMessage() != null ? thrown.getMessage() : PlainCause.text(thrown);
            var problem = new EngineException(Step.PREPARE, id, Left.INTACT, Optional.empty(), List.of(), message, PlainCause.of(thrown));
            if (loader != null) {
                try {
                    loader.close();
                } catch (IOException late) {
                    problem.addSuppressed(PlainCause.of(late));
                }
            }
            throw problem;
        }
    }

    /**
     * Engine thread. Closes the loader, exactly once.
     *
     * @throws IllegalStateException the jar was already loaded or discarded, or its loader could not be closed
     */
    void discard(PreparedJar prepared) {
        try {
            own(prepared).take().loader().close();
        } catch (IOException e) {
            throw new IllegalStateException(env.problem(EngineProblem.NOT_CLOSED, String.valueOf(prepared), PlainCause.text(e)), PlainCause.of(e));
        }
    }

    static VelocityPreparedJar own(PreparedJar prepared) {
        if (prepared instanceof VelocityPreparedJar jar) return jar;
        throw new IllegalArgumentException("not a jar that this engine prepared: " + prepared);
    }

    /** {@code ZipFile} does not compare checksums while reading, so a torn file would only show when a class is used. */
    private void checksums(Path jar) throws IOException {
        var buffer = new byte[65536];
        try (var zip = new ZipFile(jar.toFile())) {
            for (var entries = zip.entries(); entries.hasMoreElements(); ) {
                var entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                var crc = new CRC32();
                try (var in = zip.getInputStream(entry)) {
                    for (int n; (n = in.read(buffer)) >= 0; ) crc.update(buffer, 0, n);
                } catch (IOException e) {
                    throw new IOException(damaged(entry.getName()), e);
                }
                if (entry.getCrc() >= 0 && entry.getCrc() != crc.getValue()) throw new IOException(damaged(entry.getName()));
            }
        }
    }

    private String damaged(String entry) {
        return env.problem(EngineProblem.DAMAGED_ENTRY, entry);
    }
}
