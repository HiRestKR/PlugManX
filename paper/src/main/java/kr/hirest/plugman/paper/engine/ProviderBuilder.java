package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import io.papermc.paper.plugin.provider.type.paper.PaperPluginParent;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarFile;

/**
 * Lets the server's own file type build the providers of a jar, which runs its PluginLoader, and closes what was built
 * when that fails. {@link #build} touches no loader group and may run on any thread, except for an open class loader:
 * the server puts such a loader into its global group while it is constructed, so {@link #buildOpen} runs on the main
 * thread.
 */
final class ProviderBuilder {
    private final Function<PaperPluginParent, ? extends ClassLoader> loaderOf;
    private final Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global;
    private final Consumer<ConfiguredPluginClassLoader> unregister;

    /**
     * @param loaderOf   the loader a paper parent holds
     * @param global     the loaders of the server's global group
     * @param unregister removes a loader from every group
     */
    ProviderBuilder(Function<PaperPluginParent, ? extends ClassLoader> loaderOf,
                    Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global,
                    Consumer<ConfiguredPluginClassLoader> unregister) {
        this.loaderOf = Objects.requireNonNull(loaderOf, "loaderOf");
        this.global = Objects.requireNonNull(global, "global");
        this.unregister = Objects.requireNonNull(unregister, "unregister");
    }

    /** The server's own class loader storage. */
    static ProviderBuilder live(Function<PaperPluginParent, ? extends ClassLoader> loaderOf) {
        var storage = PaperClassLoaderStorage.instance();
        return new ProviderBuilder(loaderOf, () -> ((PaperPluginClassLoaderStorage) storage).getGlobalGroup().getClassLoaders(), storage::unregisterClassloader);
    }

    /** Any thread. On a failure the loader that was built is closed; the jar file stays the caller's. */
    Providers build(PluginFileType<?, ?> type, JarFile file, Path path) throws Exception {
        var handler = new CapturingEntrypointHandler();
        var built = type.register(handler, file, path);
        var loader = built instanceof PaperPluginParent parent ? loaderOf.apply(parent) : null;
        if (handler.unexpected() == null && handler.plugin() != null) return new Providers(handler.plugin(), handler.bootstrap(), loader);
        var problem = new IllegalStateException(handler.unexpected() == null ? "the server made no plugin provider for " + path.getFileName()
            : "unknown entry point " + handler.unexpected());
        close(loader).forEach(problem::addSuppressed);
        throw problem;
    }

    /** Main thread: the new loader joins the global group. After a failure the group is as it was before. */
    Providers buildOpen(PluginFileType<?, ?> type, JarFile file, Path path) throws Exception {
        var before = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        before.addAll(global.get());
        try {
            return build(type, file, path);
        } catch (Throwable thrown) {
            for (var added : new ArrayList<>(global.get())) {
                if (before.contains(added)) continue;
                close((ClassLoader) added).forEach(thrown::addSuppressed);
            }
            throw thrown;
        }
    }

    /**
     * Closes a loader that will never be used and takes it out of the groups it joined. A prepared loader joined none,
     * and then no group is touched.
     *
     * @return what went wrong; nothing is thrown
     */
    List<Exception> close(ClassLoader loader) {
        var problems = new ArrayList<Exception>();
        if (loader instanceof ConfiguredPluginClassLoader configured && configured.getGroup() != null) {
            try {
                unregister.accept(configured);
            } catch (RuntimeException e) {
                problems.add(e);
            }
        }
        if (loader instanceof Closeable closeable) {
            try {
                closeable.close();
            } catch (IOException | RuntimeException e) {
                problems.add(e);
            }
        }
        return problems;
    }
}
