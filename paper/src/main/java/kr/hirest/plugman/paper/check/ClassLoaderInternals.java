package kr.hirest.plugman.paper.check;

import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import io.papermc.paper.plugin.entrypoint.classloader.group.SimpleListPluginClassLoaderGroup;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.type.paper.PaperPluginParent;
import org.bukkit.plugin.java.PluginClassLoader;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.net.URLClassLoader;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

/**
 * Private state of the plugin class loaders and their groups. Everything is required except the
 * group list, which only the concurrent-modification fix of the static class loader groups needs.
 */
public final class ClassLoaderInternals {
    private static final String SPIGOT = "org.bukkit.plugin.java.PluginClassLoader";
    private static final String PAPER_SIMPLE = "io.papermc.paper.plugin.entrypoint.classloader.PaperSimplePluginClassLoader";
    private static final String GROUP = "io.papermc.paper.plugin.entrypoint.classloader.group.SimpleListPluginClassLoaderGroup";

    private final VarHandle spigotLibraries;
    private final VarHandle paperLibraries;
    private final VarHandle providerLoader;
    private final VarHandle definedClasses;
    private final VarHandle groupLoaders;
    private final MethodHandle groupLoadersSetter;
    private final VarHandle spigotJar;
    private final VarHandle paperJar;
    private final MethodHandle spigotFind;
    private final MethodHandle paperFind;

    ClassLoaderInternals(Handles h) {
        spigotLibraries = h.field(PluginClassLoader.class, "libraryLoader", true);
        paperLibraries = h.field(PaperPluginClassLoader.class, "libraryLoader", true);
        providerLoader = h.field(PaperPluginParent.class, "classLoader", true);
        definedClasses = h.field(SPIGOT, "classes", true);
        groupLoaders = h.field(GROUP, "classloaders", false);
        groupLoadersSetter = h.setter(GROUP, "classloaders", false);
        spigotJar = h.field(SPIGOT, "jar", false);
        paperJar = h.field(PAPER_SIMPLE, "jar", false);
        spigotFind = h.inherited(PluginClassLoader.class, "findLoadedClass", false, Class.class, String.class);
        paperFind = h.inherited(PaperPluginClassLoader.class, "findLoadedClass", false, Class.class, String.class);
    }

    /** True for plugin loaders, whose already loaded classes can be asked. Library loaders are plain JDK loaders and are skipped. */
    public boolean canFindLoaded(ClassLoader loader) {
        return loader instanceof PluginClassLoader || loader instanceof PaperPluginClassLoader;
    }

    /**
     * The class this plugin loader has already loaded or defined under that name, or null. Loads and initialises
     * nothing (06 A27). Optional: when this server lacks the member the call throws {@link MissingInternalException}.
     *
     * @throws IllegalArgumentException for a loader that is not a plugin loader, see {@link #canFindLoaded}
     */
    public Class<?> findLoadedClass(ClassLoader loader, String name) {
        MethodHandle handle;
        if (loader instanceof PluginClassLoader) handle = Handles.need(spigotFind, SPIGOT + "#findLoadedClass");
        else if (loader instanceof PaperPluginClassLoader) handle = Handles.need(paperFind, PaperPluginClassLoader.class.getName() + "#findLoadedClass");
        else throw new IllegalArgumentException(loader.getClass().getName() + " is not a plugin class loader");
        try {
            return (Class<?>) handle.invoke(loader, name);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }

    /** The loader that holds the libraries of a plugin.yml plugin, or {@code null}. */
    public ClassLoader spigotLibraries(PluginClassLoader loader) {
        return (ClassLoader) spigotLibraries.get(loader);
    }

    /** The loader that holds the libraries of a paper plugin, or {@code null}. */
    public URLClassLoader paperLibraries(PaperPluginClassLoader loader) {
        return (URLClassLoader) paperLibraries.get(loader);
    }

    /**
     * Optional: the jar file a plugin loader has open, or null for any other loader.
     *
     * @throws MissingInternalException when this server lacks the member
     */
    public JarFile jar(ClassLoader loader) {
        if (loader instanceof PluginClassLoader) return (JarFile) Handles.need(spigotJar, SPIGOT + "#jar").get(loader);
        if (loader instanceof PaperPluginClassLoader) return (JarFile) Handles.need(paperJar, PAPER_SIMPLE + "#jar").get(loader);
        return null;
    }

    /** The class loader a paper plugin provider made; also set when its load failed half way. */
    public PaperPluginClassLoader loaderOf(PaperPluginParent parent) {
        return (PaperPluginClassLoader) providerLoader.get(parent);
    }

    /** The classes this loader defined itself. */
    @SuppressWarnings("unchecked")
    public Map<String, Class<?>> definedClasses(PluginClassLoader loader) {
        return (Map<String, Class<?>>) definedClasses.get(loader);
    }

    /** Optional: the loaders of a group, as the server's own list object. */
    @SuppressWarnings("unchecked")
    public List<ConfiguredPluginClassLoader> groupLoaders(SimpleListPluginClassLoaderGroup group) {
        return (List<ConfiguredPluginClassLoader>) Handles.need(groupLoaders, GROUP + "#classloaders").get(group);
    }

    /** Optional: replaces the final list of a group, for example with a copy-on-write list. */
    public void groupLoaders(SimpleListPluginClassLoaderGroup group, List<ConfiguredPluginClassLoader> replacement) {
        try {
            Handles.need(groupLoadersSetter, GROUP + "#classloaders").invoke(group, replacement);
        } catch (Throwable e) {
            throw Handles.unwrap(e);
        }
    }
}
