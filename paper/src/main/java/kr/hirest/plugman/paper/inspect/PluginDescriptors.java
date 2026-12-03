package kr.hirest.plugman.paper.inspect;

import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import io.papermc.paper.plugin.provider.configuration.serializer.constraints.PluginConfigConstraints;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.platform.InvalidPluginException;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.spongepowered.configurate.ConfigurateException;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;

/**
 * Reads {@code paper-plugin.yml} or {@code plugin.yml} of a jar with the parsers of the server itself. The type is decided
 * as the server does: a paper descriptor wins when both exist, and a jar opened for a newer Java version sees the files
 * of that version. The parsers register nothing, but the paper one fills the server's static table of API versions, which
 * the main thread also uses without a lock; parses are therefore serialised among themselves, and
 * {@link PaperJarInspector#warmUp} lets the main thread enter the versions that are already known, which leaves a new
 * version in a descriptor as the only (rare) case that can still collide with the main thread.
 *
 * <p>Everything that is wrong with the jar itself is an {@link InvalidPluginException} with the parser's text.
 */
final class PluginDescriptors {
    static final String PAPER = "paper-plugin.yml";
    static final String SPIGOT = "plugin.yml";
    private static final String SPARK_MAIN = "me.lucko.spark.bukkit.BukkitSparkPlugin";
    private static final String PREFER_SPARK = "paper.preferSparkPlugin";
    private static final int MAX_DESCRIPTOR = 1 << 20;
    private static final Object PARSE = new Object();

    /**
     * What the descriptor says, without the class version.
     *
     * @param bootstrapper the bootstrapper class of a paper plugin, otherwise null
     * @param loader       the plugin loader class (paper {@code loader}, plugin.yml {@code paper-plugin-loader}), or null
     * @param libraries    the {@code libraries} of a plugin.yml, empty for a paper plugin
     * @param commands     labels and aliases of the plugin.yml {@code commands}
     */
    record Parsed(PluginId id, String version, PluginKind kind, Set<PluginId> required, Set<PluginId> optional,
                  Set<PluginId> loadBefore, Set<String> provides, String main, String bootstrapper, String loader,
                  boolean openClassloader, List<String> libraries, Set<String> commands) {
    }

    private PluginDescriptors() {
    }

    /**
     * @param file the file name, for messages
     * @throws InvalidPluginException there is no descriptor, or the parser or the server's checks refuse it; the text is theirs
     */
    static Parsed read(JarFile jar, String file, ApiRange api) throws IOException {
        return read(jar, file, api, PaperPluginMeta::create);
    }

    /** The parser of a paper descriptor; a parameter so that a test can make it fail. */
    @FunctionalInterface
    interface PaperParser {
        PaperPluginMeta parse(BufferedReader reader) throws IOException;
    }

    static Parsed read(JarFile jar, String file, ApiRange api, PaperParser parser) throws IOException {
        var paper = jar.getJarEntry(PAPER);
        var spigot = jar.getJarEntry(SPIGOT);
        if (paper == null && spigot == null) {
            if (jar.getEntry("META-INF/versions.list") != null) throw new InvalidPluginException(file + " is a server jar, not a plugin");
            throw new InvalidPluginException(file + " has neither " + PAPER + " nor " + SPIGOT + ", it is not a plugin");
        }
        var name = paper != null ? PAPER : SPIGOT;
        try (var in = jar.getInputStream(paper != null ? paper : spigot)) {
            var bytes = in.readNBytes(MAX_DESCRIPTOR + 1);
            if (bytes.length > MAX_DESCRIPTOR) throw new InvalidPluginException(name + " of " + file + " is larger than " + (MAX_DESCRIPTOR >> 20) + " MB");
            var parsed = paper != null ? paper(new ByteArrayInputStream(bytes), parser) : spigot(new ByteArrayInputStream(bytes), api);
            if (parsed.id().name().equals("spark") && SPARK_MAIN.equals(parsed.main()) && !Boolean.getBoolean(PREFER_SPARK)) {
                throw new InvalidPluginException(file + " is the spark plugin; this server bundles spark and skips it"
                    + " (start with -D" + PREFER_SPARK + "=true to load the plugin instead)");
            }
            var ownClasses = parsed.loader() == null && parsed.libraries().isEmpty();
            if (ownClasses && jar.getJarEntry(parsed.main().replace('.', '/') + ".class") == null) {
                throw new InvalidPluginException(name + " of " + file + ": the main class " + parsed.main() + " is not in the jar");
            }
            if (parsed.loader() != null && jar.getJarEntry(parsed.loader().replace('.', '/') + ".class") == null) {
                throw new InvalidPluginException(name + " of " + file + ": the loader class " + parsed.loader() + " is not in the jar");
            }
            var bootstrapper = parsed.bootstrapper();
            if (bootstrapper != null && parsed.loader() == null && jar.getJarEntry(bootstrapper.replace('.', '/') + ".class") == null) {
                throw new InvalidPluginException(name + " of " + file + ": the bootstrapper class " + bootstrapper + " is not in the jar");
            }
            return parsed;
        } catch (ConfigurateException | InvalidDescriptionException e) {
            throw new InvalidPluginException(name + " of " + file + ": " + text(e), e);
        } catch (InvalidPluginException e) {
            throw e;
        } catch (IOException e) {
            throw e;
        } catch (java.util.ConcurrentModificationException e) {
            // the server's table of API versions was changed by the main thread meanwhile: nothing is wrong with the jar
            throw new IOException(name + " of " + file + " could not be read this time: " + e, e);
        } catch (RuntimeException e) {
            throw new InvalidPluginException(name + " of " + file + ": " + text(e), e);
        }
    }

    private static Parsed paper(java.io.InputStream in, PaperParser parser) throws IOException {
        PaperPluginMeta meta;
        try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            synchronized (PARSE) {
                meta = parser.parse(reader);
            }
        }
        var names = DependencyNames.of(meta);
        return new Parsed(new PluginId(meta.getName()), meta.getVersion(), PluginKind.PAPER, names.required(), names.optional(),
            names.loadBefore(), new LinkedHashSet<>(meta.getProvidedPlugins()), meta.getMainClass(),
            meta.getBootstrapper(), meta.getLoader(), meta.hasOpenClassloader(), List.of(), Set.of());
    }

    private static Parsed spigot(java.io.InputStream in, ApiRange api) throws IOException, InvalidDescriptionException {
        var description = new PluginDescriptionFile(in);
        var refused = api.problem(description.getAPIVersion());
        if (refused.isPresent()) throw new InvalidDescriptionException(refused.get());
        for (var hard : description.getDepend()) {
            if (hard.isBlank()) throw new InvalidDescriptionException("depend holds a blank plugin name");
        }
        var raw = description.getRawName();
        if (PluginConfigConstraints.RESERVED_KEYS.contains(raw.toLowerCase(Locale.ROOT))) {
            throw new InvalidDescriptionException("Restricted name, cannot use " + raw + " as a plugin name.");
        }
        if (raw.indexOf(' ') != -1) {
            throw new InvalidDescriptionException("Restricted name, cannot use 0x20 (space character) in a plugin name.");
        }
        var commands = new TreeSet<String>();
        description.getCommands().forEach((label, settings) -> {
            commands.add(label);
            var aliases = settings.get("aliases");
            if (aliases instanceof Iterable<?> list) list.forEach(alias -> commands.add(String.valueOf(alias)));
            else if (aliases != null) commands.add(aliases.toString());
        });
        var names = DependencyNames.of(description);
        return new Parsed(new PluginId(description.getName()), description.getVersion(), PluginKind.BUKKIT,
            names.required(), names.optional(), names.loadBefore(),
            new LinkedHashSet<>(description.getProvides()), description.getMain(), null, description.getPaperPluginLoader(),
            false, List.copyOf(description.getLibraries()), commands);
    }

    private static String text(Exception e) {
        var message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
