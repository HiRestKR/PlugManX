package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarFile;

/**
 * A prepared jar: an open jar file and, unless the class loader is an open one, the server's providers. No class of the
 * plugin is loaded yet. It hands its contents out exactly once, to a load or to a discard, and refers to nothing
 * afterwards, so core may keep it for as long as it likes. Any thread.
 */
final class PaperPreparedJar implements PreparedJar {
    /**
     * @param providers  null for an open class loader, whose providers are built on the main thread after the unload
     * @param classNames the classes of the jar, read off the main thread; a failed load needs them to find its event classes
     */
    record Contents(PluginFileType<?, ?> type, Path path, JarFile file, PluginMeta meta, Providers providers, List<String> classNames) {
        /** The providers; builds them now for an open class loader, which runs its PluginLoader once more. Main thread. */
        Contents built(ProviderBuilder builder) throws Exception {
            if (providers != null) return this;
            var made = builder.buildOpen(type, file, path);
            return new Contents(type, path, file, made.meta(), made, classNames);
        }

        /** Closes the loader and the jar file; harmless for what is closed already. Returns what went wrong. */
        List<Exception> close(ProviderBuilder builder) {
            var problems = new ArrayList<Exception>();
            if (providers != null) problems.addAll(builder.close(providers.loader()));
            try {
                file.close();
            } catch (IOException e) {
                problems.add(e);
            }
            return problems;
        }
    }

    private final Path jar;
    private final JarDescriptor descriptor;
    private final AtomicReference<Contents> contents;

    PaperPreparedJar(Path jar, JarDescriptor descriptor, Contents contents) {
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
     * Hands the contents over; from then on the caller closes them.
     *
     * @throws IllegalStateException when they were already handed over: a prepared jar is loaded or discarded once
     */
    Contents take() {
        var held = contents.getAndSet(null);
        if (held == null) throw new IllegalStateException(this + " was already loaded or discarded");
        return held;
    }

    @Override
    public String toString() {
        return descriptor.id().name() + " " + descriptor.version() + " (" + jar.getFileName() + ")";
    }
}
