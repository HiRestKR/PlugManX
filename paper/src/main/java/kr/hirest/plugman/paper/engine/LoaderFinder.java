package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import kr.hirest.plugman.paper.check.ClassLoaderInternals;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.PluginClassLoader;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Finds the class loaders of a plugin by identity: the one of its instance, the one its provider made, and those in the
 * server's global group that carry the very meta object (06 A4: a constructor that throws leaves only that one), each
 * with the loader of its libraries. Reads only. Main thread.
 */
final class LoaderFinder {
    private final Function<ClassLoader, ClassLoader> librariesOf;
    private final Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global;

    /**
     * @param librariesOf the library loader of a plugin loader, or null
     * @param global      the loaders of the server's global group
     */
    LoaderFinder(Function<ClassLoader, ClassLoader> librariesOf, Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global) {
        this.librariesOf = Objects.requireNonNull(librariesOf, "librariesOf");
        this.global = Objects.requireNonNull(global, "global");
    }

    static LoaderFinder live(ClassLoaderInternals internals, Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global) {
        return new LoaderFinder(loader -> switch (loader) {
            case PluginClassLoader spigot -> internals.spigotLibraries(spigot);
            case PaperPluginClassLoader paper -> internals.paperLibraries(paper);
            default -> null;
        }, global);
    }

    /**
     * @param plugin   null when it was never made
     * @param provided the loader a provider made, or null
     */
    List<ClassLoader> find(PluginMeta meta, Plugin plugin, ClassLoader provided) {
        var seen = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        var out = new ArrayList<ClassLoader>();
        if (plugin != null && plugin.getClass().getClassLoader() instanceof ConfiguredPluginClassLoader own) add((ClassLoader) own, seen, out);
        add(provided, seen, out);
        for (var loader : new ArrayList<>(global.get())) if (loader.getConfiguration() == meta) add((ClassLoader) loader, seen, out);
        for (var loader : List.copyOf(out)) add(librariesOf.apply(loader), seen, out);
        return out;
    }

    private static void add(ClassLoader loader, Collection<ClassLoader> seen, List<ClassLoader> out) {
        if (loader != null && seen.add(loader)) out.add(loader);
    }
}
