package kr.hirest.plugman.paper.testkit;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;

/** A class loader that the server's groups know by its meta, and that records being closed. */
public class ZombieLoader extends URLClassLoader implements ConfiguredPluginClassLoader {
    private final PluginMeta meta;
    private final boolean failsToClose;
    public boolean closed;

    private final java.util.Set<String> own;

    public ZombieLoader(PluginMeta meta, boolean failsToClose, Class<?>... own) {
        super(new URL[0], own.length == 0 ? null : ZombieLoader.class.getClassLoader());
        this.meta = meta;
        this.failsToClose = failsToClose;
        this.own = java.util.Set.of(java.util.Arrays.stream(own).map(Class::getName).toArray(String[]::new));
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!own.contains(name)) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            var loaded = findLoadedClass(name);
            if (loaded != null) return loaded;
            try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                var bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** A new instance of a class this loader defines. */
    public Object instance(Class<?> type) {
        try {
            return loadClass(type.getName()).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public PluginMeta getConfiguration() {
        return meta;
    }

    @Override
    public Class<?> loadClass(String name, boolean resolve, boolean checkGlobal, boolean checkLibraries) throws ClassNotFoundException {
        throw new ClassNotFoundException(name);
    }

    @Override
    public void init(JavaPlugin plugin) {
    }

    @Override
    public JavaPlugin getPlugin() {
        return null;
    }

    @Override
    public PluginClassLoaderGroup getGroup() {
        return null;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        if (failsToClose) throw new IOException("file is locked");
        super.close();
    }
}
