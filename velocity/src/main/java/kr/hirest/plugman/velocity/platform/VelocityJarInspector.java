package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipFile;

/**
 * Reads a plugin jar without loading a class of it: the descriptor ({@code velocity-plugin.json}), the class version of
 * the main class, and what its classes refer to (see {@link ClassFeatures}): own threads, shutdown hooks, JDBC drivers,
 * netty pipeline changes, the packet registry, permission providers, handler adapters, and login-path handlers that can
 * suspend a login (06-amendments B7). Findings carry the id of the descriptor. Never on the engine thread: it reads every
 * class of the jar.
 *
 * <p>Classes under {@code META-INF/} are not read (other Java versions of a multi-release jar repeat the base classes).
 * A class that cannot be parsed makes the whole inspection fail, because a feature in it could be missed; for a running
 * plugin that is only unloaded or disabled an unreadable jar means no findings.
 */
public final class VelocityJarInspector implements JarInspector {
    private static final String DRIVERS = "META-INF/services/java.sql.Driver";
    private static final java.util.regex.Pattern NATIVE = java.util.regex.Pattern.compile("[.](so|dll|dylib|jnilib)$");

    @Override
    public JarDescriptor descriptor(Path jar) throws IOException {
        return PluginJson.read(jar);
    }

    @Override
    public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
        if (running.isPresent() && (op == Op.UNLOAD || op == Op.DISABLE)) return ofRunning(jar, running.get());
        return scan(jar, PluginJson.read(jar).id());
    }

    /** A plugin that only goes down needs no readable jar: without one there are no static findings (K24). */
    private static List<FeatureFinding> ofRunning(Path jar, PluginInfo running) {
        try {
            return scan(jar, running.id());
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    private static List<FeatureFinding> scan(Path jar, PluginId id) throws IOException {
        var findings = new Findings();
        try (var zip = new ZipFile(jar.toFile())) {
            if (zip.getEntry(DRIVERS) != null) findings.add(Feature.JDBC_DRIVER, Support.WORKS, DRIVERS);
            for (var entry : java.util.Collections.list(zip.entries())) {
                var name = entry.getName();
                if (NATIVE.matcher(name).find()) findings.add(Feature.NATIVE_CODE, Support.WORKS, name);
                if (entry.isDirectory() || !name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                try (var in = zip.getInputStream(entry)) {
                    ClassFeatures.scan(in.readAllBytes(), findings);
                } catch (IllegalArgumentException | IllegalStateException e) {
                    throw new IOException("the class " + name + " of " + jar.getFileName() + " cannot be read: " + e.getMessage(), e);
                }
            }
        }
        return findings.list(id);
    }
}
