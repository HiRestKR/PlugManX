package kr.hirest.plugman.leaf.inspect;

import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

/**
 * Reads plugin jars of Leaf and Paper without loading or initialising a class of them and without the network: the
 * descriptor with the server's own parsers, and the features of the support matrix from the constant pools of the class
 * files and the entry names (see {@link FeatureRules} for what counts where). Any thread but main: it reads every class
 * of the jar (about 120 ms for 3,000 classes, measured). It keeps no cache; core caches by file hash.
 *
 * <p>With a running plugin, UNLOAD and DISABLE never open the jar (it may be gone or replaced): only what the live server
 * says counts (K24). RELOAD and RESTART add the live findings to the static ones. The registry findings depend on the
 * operation (K25): WORKS for RELOAD, RESTART and ENABLE, otherwise FORCE_ONLY (compose) or REFUSED (entryAdd).
 *
 * <p>Blind spots: classes that are only reached by computed names, reflection, or service files are not followed, so a
 * feature that only they use can be missed except for natives, netty, JDBC and shutdown hooks, which are found in every
 * class. A bundled data pack counts only when the bootstrapper hands it over (DATAPACK_DISCOVERY); its JSON of registries
 * that the server reads only at start works when the live registry holds every entry already, else it needs a restart.
 */
public final class LeafJarInspector implements JarInspector {
    private final LiveFindings live;
    private final LiveRegistries registries;
    private final ApiRange api;
    private final Consumer<String> debug;
    private final JarScan.Limits limits;

    /**
     * @param live       what only the running server knows about a plugin
     * @param registries the live registries, asked about the JSON of a bundled data pack
     * @param api        the API versions that the server accepts for a plugin.yml plugin
     * @param debug      receives one line per jar that has class files it could not parse
     */
    public LeafJarInspector(LiveFindings live, LiveRegistries registries, ApiRange api, Consumer<String> debug) {
        this(live, registries, api, debug, JarScan.Limits.DEFAULT);
    }

    LeafJarInspector(LiveFindings live, LiveRegistries registries, ApiRange api, Consumer<String> debug, JarScan.Limits limits) {
        this.api = Objects.requireNonNull(api, "api");
        this.limits = limits;
        this.live = Objects.requireNonNull(live, "live");
        this.registries = Objects.requireNonNull(registries, "registries");
        this.debug = Objects.requireNonNull(debug, "debug");
    }

    /**
     * Enters API versions into the server's version table from the calling thread, so that the descriptors that name them
     * need no new entry while a plan reads them on a worker thread. Call it on the main thread at start (and after a new
     * plugin was added) with the {@code api-version} of the installed plugins; text that is no version is ignored.
     */
    public void warmUp(java.util.Collection<String> apiVersions) {
        for (var version : apiVersions) {
            try {
                org.bukkit.craftbukkit.util.ApiVersion.getOrCreateVersion(version);
            } catch (IllegalArgumentException e) {
                // a descriptor with this text is refused when it is read
            }
        }
    }

    @Override
    public JarDescriptor descriptor(Path jar) throws IOException {
        try (var file = open(jar)) {
            var parsed = PluginDescriptors.read(file, name(jar), api);
            return new JarDescriptor(parsed.id(), parsed.version(), parsed.kind(), parsed.required(), parsed.optional(),
                parsed.loadBefore(), parsed.provides(), parsed.main(),
                JarScan.classVersion(file, java.util.Arrays.asList(parsed.main(), parsed.bootstrapper(), parsed.loader())));
        }
    }

    @Override
    public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
        var liveFindings = running.isPresent() && op != Op.LOAD && op != Op.ENABLE ? live.of(running.get()) : List.<FeatureFinding>of();
        if (running.isPresent() && (op == Op.UNLOAD || op == Op.DISABLE)) return List.copyOf(liveFindings);
        List<FeatureFinding> found;
        try (var file = open(jar)) {
            var parsed = PluginDescriptors.read(file, name(jar), api);
            var scan = JarScan.read(file, limits);
            if (scan.skipped() > 0) {
                debug.accept(scan.skipped() + " class file(s) of " + name(jar) + " cannot be parsed and were skipped, first: " + scan.firstSkipped());
            }
            found = FeatureRules.evaluate(parsed, scan, op, running, registries);
        } catch (RuntimeException e) {
            throw new IOException(name(jar) + " cannot be inspected: " + e, e);
        }
        if (liveFindings.isEmpty()) return found;
        var all = new ArrayList<>(found);
        all.addAll(liveFindings);
        return List.copyOf(all);
    }

    /** Opens the jar the way the server does: checking signatures and showing the entries of this Java version. */
    private static JarFile open(Path jar) throws IOException {
        try {
            return new JarFile(jar.toFile(), true, ZipFile.OPEN_READ, JarFile.runtimeVersion());
        } catch (SecurityException e) {
            throw new IOException(name(jar) + " has an invalid signature: " + e.getMessage(), e);
        }
    }

    private static String name(Path jar) {
        var name = jar.getFileName();
        return name == null ? jar.toString() : name.toString();
    }
}
