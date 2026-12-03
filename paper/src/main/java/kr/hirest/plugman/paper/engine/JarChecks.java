package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.paper.inspect.DependencyNames;
import org.bukkit.plugin.PluginDescriptionFile;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.jar.JarFile;
import java.util.zip.CRC32;

/**
 * What a jar alone decides about whether it can be loaded: the names of the descriptor, the versions of the classes the
 * server will start with, and the checksum of every entry. Nothing is loaded or defined. Reads the whole jar, so never
 * on the main thread; a problem is an {@link EngineProblem.Found}.
 */
final class JarChecks {
    private static final int FIRST_CLASS_VERSION = 44;
    private static final String SPARK_MAIN = "me.lucko.spark.bukkit.BukkitSparkPlugin";
    private static final String PREFER_SPARK = "paper.preferSparkPlugin";

    private JarChecks() {
    }

    /** The server bundles spark and skips the plugin, unless it was started with the property that prefers the plugin. */
    static void refuseSpark(PluginMeta meta) throws EngineProblem.Found {
        if (meta.getName().equals("spark") && SPARK_MAIN.equals(meta.getMainClass()) && !Boolean.getBoolean(PREFER_SPARK)) {
            throw new EngineProblem.Found(EngineProblem.SPARK);
        }
    }

    /** {@code ZipFile} does not check checksums while reading, so a torn file would only show when a class is used. */
    static void checksums(JarFile jar) throws EngineProblem.Found {
        var buffer = new byte[65536];
        for (var entries = jar.entries(); entries.hasMoreElements(); ) {
            var entry = entries.nextElement();
            if (entry.isDirectory()) continue;
            var crc = new CRC32();
            try (var in = jar.getInputStream(entry)) {
                for (int n; (n = in.read(buffer)) >= 0; ) crc.update(buffer, 0, n);
            } catch (IOException | SecurityException e) {
                throw new EngineProblem.Found(EngineProblem.DAMAGED_ENTRY, entry.getName(), String.valueOf(e.getMessage()));
            }
            if (entry.getCrc() >= 0 && entry.getCrc() != crc.getValue()) throw new EngineProblem.Found(EngineProblem.WRONG_CHECKSUM, entry.getName());
        }
    }

    /** The names of the classes in the jar, from the entries alone, as the loader sees them. */
    static List<String> classNames(JarFile jar) {
        return jar.versionedStream().map(entry -> entry.getName())
            .filter(name -> name.endsWith(".class") && !name.startsWith("META-INF/") && !name.endsWith("-info.class"))
            .map(name -> name.substring(0, name.length() - ".class".length()).replace('/', '.')).toList();
    }

    /**
     * Reads the version of the main class and checks bootstrapper and plugin loader too. A main class that is not in
     * the jar is allowed only when the plugin brings libraries that could hold it; its version is then 0.
     */
    static JarDescriptor descriptor(JarFile jar, PluginMeta meta) throws IOException, EngineProblem.Found {
        var dependencies = DependencyNames.of(meta);
        String loader;
        String bootstrapper = null;
        boolean libraries;
        if (meta instanceof PaperPluginMeta paper) {
            loader = paper.getLoader();
            bootstrapper = paper.getBootstrapper();
            libraries = loader != null;
        } else if (meta instanceof PluginDescriptionFile spigot) {
            loader = spigot.getPaperPluginLoader();
            libraries = loader != null || !spigot.getLibraries().isEmpty();
        } else {
            throw new EngineProblem.Found(EngineProblem.UNKNOWN_DESCRIPTOR, meta.getClass().getName());
        }
        if (loader != null) classVersion(jar, "plugin loader", loader, false);
        if (bootstrapper != null) classVersion(jar, "bootstrapper", bootstrapper, libraries);
        var version = classVersion(jar, "main class", meta.getMainClass(), libraries);
        return new JarDescriptor(new PluginId(meta.getName()), meta.getVersion() == null ? "" : meta.getVersion(),
            meta instanceof PaperPluginMeta ? PluginKind.PAPER : PluginKind.BUKKIT,
            dependencies.required(), dependencies.optional(), dependencies.loadBefore(), new LinkedHashSet<>(meta.getProvidedPlugins()), meta.getMainClass(), version);
    }

    private static int classVersion(JarFile jar, String role, String name, boolean mayBeElsewhere) throws IOException, EngineProblem.Found {
        var entry = jar.getJarEntry(name.replace('.', '/') + ".class");
        if (entry == null) {
            if (mayBeElsewhere) return 0;
            throw new EngineProblem.Found(EngineProblem.MISSING_CLASS, role, name);
        }
        try (var in = new DataInputStream(jar.getInputStream(entry))) {
            if (in.readInt() != 0xCAFEBABE) throw new EngineProblem.Found(EngineProblem.NOT_A_CLASS, role, name);
            in.readUnsignedShort();
            var major = in.readUnsignedShort();
            var newest = Runtime.version().feature() + FIRST_CLASS_VERSION;
            if (major <= newest) return major;
            throw new EngineProblem.Found(EngineProblem.NEWER_JAVA, role, name, String.valueOf(major - FIRST_CLASS_VERSION), String.valueOf(newest - FIRST_CLASS_VERSION));
        } catch (EOFException e) {
            throw new EngineProblem.Found(EngineProblem.NOT_A_CLASS, role, name);
        }
    }
}
