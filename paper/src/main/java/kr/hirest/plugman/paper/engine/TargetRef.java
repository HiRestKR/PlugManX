package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import kr.hirest.plugman.paper.command.CommandTarget;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

/**
 * What an unload removes: the meta of the plugin, its instance (null when the constructor failed) and its class
 * loaders (plugin loader and library loader). Every question is answered by identity: a plugin is owned when it is the
 * instance, an object is owned when its class was defined by one of the loaders. Names never decide, because
 * {@code PluginBase.equals} compares names and a new instance of the same name must not look owned.
 *
 * <p>Any thread, except that {@link #jarClassNames()} reads the jar files once.
 */
public final class TargetRef implements CommandTarget {
    private final PluginMeta meta;
    private final Plugin plugin;
    private final List<ClassLoader> loaders;
    /** The same, for the question that is asked of every node of the command tree. */
    private final ClassLoader[] defining;
    private volatile Set<String> classNames;

    /**
     * @param plugin  the instance, or {@code null} when it was never made
     * @param loaders loaders of the plugin and of its libraries; the list is copied
     */
    public TargetRef(PluginMeta meta, Plugin plugin, List<? extends ClassLoader> loaders) {
        this.meta = Objects.requireNonNull(meta, "meta");
        this.plugin = plugin;
        this.loaders = List.copyOf(loaders);
        defining = this.loaders.toArray(ClassLoader[]::new);
    }

    @Override
    public PluginMeta meta() {
        return meta;
    }

    /** The instance, or {@code null}. */
    @Override
    public Plugin plugin() {
        return plugin;
    }

    public List<ClassLoader> loaders() {
        return loaders;
    }

    public String name() {
        return meta.getName();
    }

    /** True when the class of {@code x} was defined by one of the loaders; also for lambdas and proxies made there. */
    @Override
    public boolean classOwned(Object x) {
        return x != null && ownsClass(x.getClass());
    }

    /** True when the class itself was defined by one of the loaders. */
    public boolean ownsClass(Class<?> type) {
        var loader = type.getClassLoader();
        if (loader == null) return false;
        for (var own : defining) if (own == loader) return true;
        return false;
    }

    /**
     * True for the instance. Without an instance a plugin counts only when it carries the very meta object, so the
     * server's half-made objects of a failed load are found.
     */
    @Override
    public boolean owns(Plugin candidate) {
        if (candidate == null) return false;
        if (plugin != null) return candidate == plugin;
        return candidate.getPluginMeta() == meta;
    }

    /**
     * Names of the classes in the jars that the loaders read, from the file entries only; nothing is loaded. Computed
     * on first use. Reads whole jars: for async use only, never on the main thread. The main thread asks the loaders
     * which classes they already hold instead (06 A27).
     *
     * @throws UncheckedIOException when a jar cannot be read
     */
    public Set<String> jarClassNames() {
        var names = classNames;
        if (names == null) classNames = names = scan();
        return names;
    }

    private Set<String> scan() {
        var out = new TreeSet<String>();
        for (var loader : loaders) {
            if (!(loader instanceof URLClassLoader urls)) continue;
            for (var url : urls.getURLs()) read(url, out);
        }
        return Collections.unmodifiableSet(out);
    }

    private static void read(URL url, Set<String> out) {
        if (!"file".equals(url.getProtocol())) return;
        Path path;
        try {
            path = Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException("not a file address: " + url, e);
        }
        if (!Files.isRegularFile(path)) return;
        try (var jar = new JarFile(path.toFile())) {
            for (var entries = jar.entries(); entries.hasMoreElements(); ) {
                var name = entries.nextElement().getName();
                if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
                if (name.equals("module-info.class") || name.endsWith("/package-info.class")) continue;
                out.add(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + path, e);
        }
    }
}
