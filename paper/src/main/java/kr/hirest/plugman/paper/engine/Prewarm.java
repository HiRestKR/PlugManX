package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginProviderContextImpl;
import io.papermc.paper.plugin.entrypoint.classloader.PaperSimplePluginClassLoader;
import io.papermc.paper.plugin.loader.PaperClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import io.papermc.paper.plugin.provider.util.ProviderUtil;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.LibraryLoader;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Function;
import java.util.jar.JarFile;
import java.util.logging.Logger;

/**
 * Downloads the libraries of a plugin into the local repository ahead of the load, where the server will ask for them
 * again on the main thread. Every loader made here is closed at once and joins no group. Never on the main thread.
 */
final class Prewarm {
    private final Function<PluginDescriptionFile, ? extends ClassLoader> libraries;

    /**
     * @param libraries resolves the libraries of a plugin.yml; may return null
     */
    Prewarm(Function<PluginDescriptionFile, ? extends ClassLoader> libraries) {
        this.libraries = Objects.requireNonNull(libraries, "libraries");
    }

    /** The server's own library loader, a new one each time because it keeps a session. */
    static Prewarm live(Logger log) {
        return new Prewarm(description -> new LibraryLoader(log).createLoader(description, null));
    }

    /** The {@code libraries} of a plugin.yml; nothing happens when there are none. */
    void libraries(PluginDescriptionFile description) throws IOException {
        if (description.getLibraries().isEmpty()) return;
        if (libraries.apply(description) instanceof Closeable loader) loader.close();
    }

    /** Runs the PluginLoader of a paper plugin in a throwaway loader; nothing happens when there is none. */
    void loader(Path path, JarFile file, PaperPluginMeta meta) throws IOException {
        if (meta.getLoader() == null) return;
        try (var throwaway = new PaperSimplePluginClassLoader(path, file, meta, PaperClasspathBuilder.class.getClassLoader())) {
            var prefix = meta.getLoggerPrefix() != null ? meta.getLoggerPrefix() : meta.getName();
            var builder = new PaperClasspathBuilder(PluginProviderContextImpl.create(meta, ComponentLogger.logger(prefix), path));
            ProviderUtil.loadClass(meta.getLoader(), PluginLoader.class, throwaway).classloader(builder);
            builder.buildLibraryPaths();
        }
    }
}
