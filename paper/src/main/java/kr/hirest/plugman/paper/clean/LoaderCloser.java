package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.ClassLoaderInternals;
import org.bukkit.plugin.java.PluginClassLoader;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The last part of an unload (design step 5 end, 06 A4): unregisters the target's loaders from the server's class loader
 * groups and closes them with the library loaders of a plugin.yml or paper plugin. Also finds zombie loaders: a loader of
 * the target's meta that is still in the global group because a load failed half way, which closes and unregisters them
 * too. Every action on every loader is guarded on its own, so one failure leaves nothing else open; a loader that cannot
 * be closed is reported with the cause, not retried. A library loader is counted as a library loader whichever way round
 * it comes. {@link #closed()} holds every loader that was closed, weakly, for the unload ticket. Runs last, after every
 * step that calls plugin code. Use one object per unload. Main thread.
 */
public final class LoaderCloser implements CleanStep {
    private final Function<ClassLoader, ClassLoader> libraryOf;
    private final Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global;
    private final Consumer<ConfiguredPluginClassLoader> unregister;
    private final List<WeakReference<ClassLoader>> closed = new ArrayList<>();

    /**
     * @param global     the loaders of the server's global group
     * @param unregister removes a loader from all groups
     */
    public LoaderCloser(ClassLoaderInternals internals, Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global,
                        Consumer<ConfiguredPluginClassLoader> unregister) {
        this(loader -> loader instanceof PluginClassLoader spigot ? internals.spigotLibraries(spigot)
            : loader instanceof PaperPluginClassLoader paper ? internals.paperLibraries(paper) : null, global, unregister);
    }

    LoaderCloser(Function<ClassLoader, ClassLoader> libraryOf, Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global,
                 Consumer<ConfiguredPluginClassLoader> unregister) {
        this.libraryOf = Objects.requireNonNull(libraryOf, "libraryOf");
        this.global = Objects.requireNonNull(global, "global");
        this.unregister = Objects.requireNonNull(unregister, "unregister");
    }

    /** The server's own storage. */
    public static LoaderCloser live(ClassLoaderInternals internals) {
        var storage = PaperClassLoaderStorage.instance();
        return new LoaderCloser(internals, () -> ((PaperPluginClassLoaderStorage) storage).getGlobalGroup().getClassLoaders(), storage::unregisterClassloader);
    }

    /** The loaders closed by the last run. */
    public List<WeakReference<ClassLoader>> closed() {
        return List.copyOf(closed);
    }

    @Override
    public String name() {
        return "loaders";
    }

    @Override
    public void run(CleanRun run) {
        var failures = new Failures();
        var seen = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        var libraries = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        for (var loader : run.target().loaders()) {
            failures.attempt(() -> {
                var library = libraryOf.apply(loader);
                if (library != null) libraries.add(library);
            });
        }
        for (var loader : run.target().loaders()) close(run, failures, loader, seen, libraries);
        failures.attempt(() -> {
            for (var zombie : new ArrayList<>(global.get())) {
                if (zombie.getConfiguration() == run.target().meta() && zombie instanceof ClassLoader loader) close(run, failures, loader, seen, libraries);
            }
        });
        failures.rethrow();
    }

    private void close(CleanRun run, Failures failures, ClassLoader loader, Set<ClassLoader> seen, Set<ClassLoader> libraries) {
        if (!seen.add(loader)) return;
        if (loader instanceof ConfiguredPluginClassLoader configured) failures.attempt(() -> unregister.accept(configured));
        failures.attempt(() -> {
            var library = libraryOf.apply(loader);
            if (library != null) {
                libraries.add(library);
                close(run, failures, library, seen, libraries);
            }
        });
        shut(run, failures, loader);
        run.count(libraries.contains(loader) ? MessageKey.CLEAN_LIBRARY_LOADERS : MessageKey.CLEAN_LOADERS, 1);
    }

    private void shut(CleanRun run, Failures failures, ClassLoader loader) {
        closed.add(new WeakReference<>(loader));
        if (!(loader instanceof AutoCloseable closeable)) return;
        failures.attempt(() -> {
            try {
                closeable.close();
            } catch (Exception e) {
                run.residue(MessageKey.RESIDUE_CLOSE, run.target().name(), e.toString());
            }
        });
    }
}
