package kr.hirest.plugman.paper;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/**
 * The parts of a server whose self-check failed. Core refuses every operation before it reaches the engine; whatever
 * does reach it changes nothing. The plugin list works, from the API alone. Links no server internals. Any thread.
 */
final class ClosedParts implements ServerParts {
    private static final String WHY = "the self-check of PlugManX failed, see the console";

    private final Instant started;

    ClosedParts(Instant started) {
        this.started = started;
    }

    @Override
    public JarInspector inspector() {
        return new JarInspector() {
            @Override
            public JarDescriptor descriptor(Path jar) throws IOException {
                throw new IOException(WHY);
            }

            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
                throw new IOException(WHY);
            }
        };
    }

    @Override
    public Linkage linkage() {
        return (target, jar, candidates) -> CompletableFuture.completedFuture(new LinkReport(Map.of(), List.of()));
    }

    @Override
    public LeakProbe leakProbe() {
        return new LeakProbe() {
            @Override
            public List<Holder> cheap(UnloadTicket ticket) {
                return List.of();
            }

            @Override
            public CompletableFuture<List<Holder>> deep(UnloadTicket ticket, Duration limit) {
                return CompletableFuture.completedFuture(List.of());
            }
        };
    }

    @Override
    public Engine engine() {
        return new Engine() {
            @Override
            public CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o) {
                return CompletableFuture.failedFuture(closed(Step.PREPARE, new PluginId(jar.getFileName().toString())));
            }

            @Override
            public void discard(PreparedJar p) {
                throw new IllegalStateException(WHY);
            }

            @Override
            public UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
                throw closed(Step.PLAN, id);
            }

            @Override
            public boolean quiet(PluginId id) {
                return true;
            }

            @Override
            public LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) {
                throw new IllegalStateException(WHY);
            }

            @Override
            public UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
                throw closed(Step.PLAN, id);
            }

            @Override
            public FinishReport finishOperation(StepRecorder rec) {
                return new FinishReport(List.of(), 0, 0);
            }

            @Override
            public CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec) {
                return CompletableFuture.failedFuture(closed(Step.DATA, PluginId.OPERATION));
            }
        };
    }

    private static EngineException closed(Step step, PluginId id) {
        return new EngineException(step, id, Left.INTACT, Optional.empty(), List.of(), WHY, null);
    }

    @Override
    public Names names(Plugin plugin) {
        var meta = plugin.getPluginMeta();
        return new Names(ids(meta.getPluginDependencies()), ids(meta.getPluginSoftDependencies()), ids(meta.getLoadBeforePlugins()));
    }

    private static Set<PluginId> ids(Collection<String> names) {
        var ids = new LinkedHashSet<PluginId>();
        for (var name : names) if (!name.isBlank()) ids.add(new PluginId(name));
        return ids;
    }

    /** What plugin.yml lists; commands made in code are not known without the server's tree. */
    @Override
    public Map<PluginId, List<String>> commands() {
        return Map.of();
    }

    @Override
    public Map<String, PluginId> commandOwners() {
        var out = new TreeMap<String, PluginId>();
        for (var plugin : org.bukkit.Bukkit.getPluginManager().getPlugins()) {
            if (plugin.getPluginMeta() instanceof PluginDescriptionFile file) {
                file.getCommands().keySet().forEach(label -> out.putIfAbsent(label, new PluginId(plugin.getName())));
            }
        }
        return out;
    }

    @Override
    public Instant loadedAt(PluginId id) {
        return started;
    }

    @Override
    public void refresh(Collection<Plugin> plugins) {
    }

    @Override
    public List<Listener> listeners() {
        return List.of();
    }

    @Override
    public void start(Collection<Plugin> plugins) {
    }

    /** No operation is ever run. */
    @Override
    public void warmUp(BooleanSupplier idle, Runnable plan) {
    }

    @Override
    public void close() {
    }
}
