package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.PreparedJar;
import org.bukkit.plugin.PluginDescriptionFile;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.jar.JarFile;

/**
 * Design section 3, prepare a to d. Opens the jar, checks what the jar alone decides, and only then runs the plugin's
 * PluginLoader and resolves its libraries, off the main thread and while an older version may still be running.
 *
 * <ul>
 *   <li>paper-plugin.yml: the server builds its providers and the (still empty) class loader, which joins no group.</li>
 *   <li>paper-plugin.yml with an open class loader: only the PluginLoader runs, in a throwaway loader; the providers are
 *       built by the load, on the main thread, after the unload.</li>
 *   <li>plugin.yml: the server builds its provider, a plugin loader included, and the {@code libraries} are resolved
 *       once into the local repository, so that the load on the main thread finds them there; when that fails, so does
 *       the prepare. The same path prepares an old jar for a rollback in the same tick (06 A10).</li>
 * </ul>
 * Known limit: the server's parser enters an api-version it has not seen into a plain map, which class loading reads on
 * other threads; the same happens whenever a plugin's class loads off the main thread. The versions of installed plugins
 * are entered at start, so only a jar with a new version adds one here.
 *
 * <p>A problem closes everything that was opened and is an {@link EngineException} at PREPARE with INTACT left: no list,
 * group or storage of the server was touched, and the jar file is closed.
 */
final class JarPreparer {
    private final ProviderBuilder builder;
    private final Prewarm prewarm;
    private final EngineProblem.Texts texts;

    JarPreparer(ProviderBuilder builder, Prewarm prewarm, EngineProblem.Texts texts) {
        this.builder = Objects.requireNonNull(builder, "builder");
        this.prewarm = Objects.requireNonNull(prewarm, "prewarm");
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    /** Never on the main thread. May take as long as the plugin's downloads take. */
    PreparedJar prepare(Path jar) throws EngineException {
        var id = new PluginId(jar.getFileName().toString());
        JarFile file = null;
        Providers providers = null;
        try {
            file = new JarFile(jar.toFile(), true, JarFile.OPEN_READ, JarFile.runtimeVersion());
            var type = PluginFileType.guessType(file);
            if (type == null) throw new EngineProblem.Found(file.getEntry("META-INF/versions.list") != null ? EngineProblem.SERVER_JAR : EngineProblem.NO_DESCRIPTOR);
            PluginMeta meta = type.getConfig(file);
            id = new PluginId(meta.getName());
            JarChecks.refuseSpark(meta);
            JarChecks.checksums(file);
            var descriptor = JarChecks.descriptor(file, meta);
            if (meta instanceof PaperPluginMeta paper && paper.hasOpenClassloader()) {
                prewarm.loader(jar, file, paper);
            } else {
                providers = builder.build(type, file, jar);
                meta = providers.meta();
                if (meta instanceof PluginDescriptionFile spigot) prewarm.libraries(spigot);
            }
            return new PaperPreparedJar(jar, descriptor, new PaperPreparedJar.Contents(type, jar, file, meta, providers, JarChecks.classNames(file)));
        } catch (Throwable thrown) {
            var problem = new EngineException(Step.PREPARE, id, Left.INTACT, Optional.empty(), List.of(), text(thrown), PlainCause.of(thrown));
            if (providers != null) for (var late : builder.close(providers.loader())) problem.addSuppressed(PlainCause.of(late));
            close(file, problem);
            throw problem;
        }
    }

    /**
     * Main thread. Closes the jar file and, for a paper plugin, its loader, exactly once.
     *
     * @throws IllegalStateException when the jar was already loaded or discarded; also, after everything was tried, with
     *                               what could not be closed
     */
    void discard(PreparedJar prepared) {
        if (!(prepared instanceof PaperPreparedJar jar)) throw new IllegalArgumentException("not a jar that this engine prepared: " + prepared);
        var problems = jar.take().close(builder);
        if (problems.isEmpty()) return;
        var failure = new IllegalStateException(jar + " could not be closed: " + PlainCause.text(problems.getFirst()));
        problems.forEach(problem -> failure.addSuppressed(PlainCause.of(problem)));
        throw failure;
    }

    /** Our own checks speak for themselves; anything else is named with its type. */
    private String text(Throwable thrown) {
        return thrown instanceof EngineProblem.Found found ? found.text(texts) : PlainCause.text(thrown);
    }

    private static void close(JarFile file, Exception problem) {
        if (file == null) return;
        try {
            file.close();
        } catch (IOException e) {
            problem.addSuppressed(PlainCause.of(e));
        }
    }
}
