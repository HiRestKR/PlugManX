package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.plugin.PluginDescription;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A prepared jar: the proxy's candidate description and a plugin class loader that has the jar open, is in no list of the
 * proxy and has loaded no class. It hands them out exactly once, to a load or to a discard, and holds nothing afterwards.
 * Any thread.
 */
final class VelocityPreparedJar implements PreparedJar {
    record Contents(PluginDescription candidate, URLClassLoader loader) {
    }

    private final Path jar;
    private final JarDescriptor descriptor;
    private final AtomicReference<Contents> contents;

    VelocityPreparedJar(Path jar, JarDescriptor descriptor, Contents contents) {
        this.jar = Objects.requireNonNull(jar, "jar");
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.contents = new AtomicReference<>(Objects.requireNonNull(contents, "contents"));
    }

    @Override
    public Path jar() {
        return jar;
    }

    @Override
    public JarDescriptor descriptor() {
        return descriptor;
    }

    /**
     * Hands the contents over; from then on the caller closes the loader.
     *
     * @throws IllegalStateException they were already handed over: a prepared jar is loaded or discarded once
     */
    Contents take() {
        var taken = contents.getAndSet(null);
        if (taken == null) throw new IllegalStateException(this + " was already loaded or discarded");
        return taken;
    }

    @Override
    public String toString() {
        return descriptor.id() + " " + descriptor.version() + " (" + jar.getFileName() + ")";
    }
}
