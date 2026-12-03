package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.check.ClassLoaderInternals;
import org.bukkit.plugin.java.PluginClassLoader;

/**
 * Which classes a plugin loader already holds, asked without loading anything (06 A27). A Bukkit plugin loader keeps
 * the classes it defined in a map, which is the cheap answer; a paper plugin loader is asked with
 * {@code findLoadedClass}. Library loaders cannot be asked and are skipped.
 */
interface LoadedClasses {
    /** True when {@link #find} can answer for this loader. */
    boolean canAsk(ClassLoader loader);

    /** The class the loader holds under that name, or null. */
    Class<?> find(ClassLoader loader, String name);

    static LoadedClasses of(ClassLoaderInternals internals) {
        return new LoadedClasses() {
            @Override
            public boolean canAsk(ClassLoader loader) {
                return internals.canFindLoaded(loader);
            }

            @Override
            public Class<?> find(ClassLoader loader, String name) {
                if (loader instanceof PluginClassLoader spigot) return internals.definedClasses(spigot).get(name);
                return internals.findLoadedClass(loader, name);
            }
        };
    }
}
