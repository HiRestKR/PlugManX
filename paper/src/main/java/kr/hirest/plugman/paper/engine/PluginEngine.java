package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The engine: puts prepare, unload, load and finish in the order of the design and turns every outcome into what the
 * contract promises. Nothing it returns or throws refers to an object or exception of a plugin. Every method but
 * {@link #prepare} and {@link #discard} runs inside a main task of {@link Tasks} and refuses anything else.
 */
public final class PluginEngine implements Engine {
    private final Tasks tasks;
    private final JarPreparer preparer;
    private final Loads loads;
    private final Unloader unloader;
    private final OperationFinish finish;
    private final OperationState state;
    private final EngineServer server;
    private final LoaderFinder finder;
    private final LoadTimes times;
    private final Optional<DataReloader> data;
    private final EngineProblem.Texts texts;
    private final Function<Reason, String> text;
    private final StepTrace trace;
    private final ReloadWarm warm;

    /**
     * @param data     absent: {@code --data} fails
     * @param text     turns a reason into the finished line
     * @param problems where something is reported that no result can carry, as a finished line
     */
    record Parts(EngineServer server, LoaderFinder finder, LoadTimes times, Optional<DataReloader> data, LoadListener listener,
                 EngineProblem.Texts texts, Function<Reason, String> text, Consumer<String> problems, StepTrace trace) {
    }

    PluginEngine(Tasks tasks, JarPreparer preparer, ProviderBuilder builder, PluginActivator activator, Unloader unloader,
                 OperationFinish finish, OperationState state, Parts parts) {
        this(tasks, preparer, builder, activator, unloader, finish, state, parts, ReloadWarm.off());
    }

    /** @param warm gets the time before the main steps of every operation, and learns when one ends */
    PluginEngine(Tasks tasks, JarPreparer preparer, ProviderBuilder builder, PluginActivator activator, Unloader unloader,
                 OperationFinish finish, OperationState state, Parts parts, ReloadWarm warm) {
        this.warm = Objects.requireNonNull(warm, "warm");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.preparer = Objects.requireNonNull(preparer, "preparer");
        this.unloader = Objects.requireNonNull(unloader, "unloader");
        this.finish = Objects.requireNonNull(finish, "finish");
        this.state = Objects.requireNonNull(state, "state");
        server = Objects.requireNonNull(parts.server(), "server");
        finder = Objects.requireNonNull(parts.finder(), "finder");
        times = Objects.requireNonNull(parts.times(), "times");
        data = Objects.requireNonNull(parts.data(), "data");
        texts = Objects.requireNonNull(parts.texts(), "texts");
        text = Objects.requireNonNull(parts.text(), "text");
        trace = Objects.requireNonNull(parts.trace(), "trace");
        loads = new Loads(activator, unloader, builder, state, parts);
    }

    @Override
    public CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o) {
        try {
            if (tasks.onMain()) throw new IllegalStateException("prepare was called on the main thread");
            var start = trace.now();
            var prepared = preparer.prepare(jar);
            trace.async(Step.PREPARE, prepared.descriptor().id(), trace.now() - start);
            return CompletableFuture.completedFuture(prepared);
        } catch (EngineException e) {
            return CompletableFuture.failedFuture(e);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new EngineException(Step.PREPARE, new PluginId(jar.getFileName().toString()), Left.INTACT,
                Optional.empty(), List.of(), PlainCause.text(e), PlainCause.of(e)));
        }
    }

    /** Never on the main thread, where it would cost what it saves: it does nothing there. */
    @Override
    public void warmBeforeMain() {
        if (!tasks.onMain()) warm.beforeMain();
    }

    /** The warm-up of the code stops; PlugManX is being disabled. Any thread. */
    public void stopWarming() {
        warm.close();
    }

    /**
     * Any thread: the loader of a jar that was never loaded is in no group, so closing it touches nothing of the server.
     * Core discards on the thread that brings a jar when PlugManX is being disabled.
     */
    @Override
    public void discard(PreparedJar p) {
        preparer.discard(p);
    }

    @Override
    public UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
        main();
        // core withdraws what is begun; whoever does not must not leave half of it behind
        if (loads.begun(id)) return loads.withdraw(id, false, rec);
        return takeDown(id, find(id), CleanSteps.Mode.UNLOAD, rec);
    }

    @Override
    public UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
        main();
        var plugin = find(id);
        if (!plugin.isEnabled()) throw intact(id, texts.apply(EngineProblem.ALREADY_DISABLED, List.of(id.name())), null);
        return takeDown(id, plugin, CleanSteps.Mode.DISABLE, rec);
    }

    @Override
    public boolean quiet(PluginId id) {
        main();
        return state.quiet(id);
    }

    @Override
    public LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        main();
        return loads.load(own(p), o, rec);
    }

    @Override
    public boolean staged() {
        return true;
    }

    @Override
    public void begin(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        main();
        loads.begin(own(p), o, rec);
    }

    @Override
    public LoadedPlugin complete(PluginId id, StepRecorder rec) throws EngineException {
        main();
        return loads.complete(id, rec);
    }

    @Override
    public UnloadTicket withdraw(PluginId id, boolean keepListed, StepRecorder rec) throws EngineException {
        main();
        return loads.withdraw(id, keepListed, rec);
    }

    @Override
    public FinishReport finishOperation(StepRecorder rec) {
        main();
        try (var scope = rec.enter(Step.FINISH, PluginId.OPERATION)) {
            var left = loads.release(rec);
            var report = finish.run(state);
            return left.isEmpty() ? report : new FinishReport(report.cleaned(), report.resent(), report.resendSkipped(), left);
        } finally {
            trace.flush(tasks);
            warm.operationDone();
        }
    }

    @Override
    public CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec) {
        main();
        if (data.isEmpty()) return CompletableFuture.failedFuture(dataFailure(texts.apply(EngineProblem.NO_DATA_RELOAD, List.of()), null));
        var begun = trace.now();
        CompletableFuture<List<CleanCount>> started;
        try {
            var gone = new LinkedHashSet<>(state.ranFrom());
            gone.removeAll(server.runningJars());
            started = data.get().reload(rec, gone);
        } catch (RuntimeException | LinkageError e) {
            return CompletableFuture.failedFuture(dataFailure(PlainCause.text(e), PlainCause.of(e)));
        }
        var out = new CompletableFuture<List<CleanCount>>();
        started.whenComplete((counts, thrown) -> {
            trace.async(Step.DATA, PluginId.OPERATION, trace.now() - begun);
            if (data.get().resentByServer()) state.commandsSent();
            if (thrown == null) {
                out.complete(counts);
            } else if (thrown instanceof EngineException known) {
                out.completeExceptionally(known);
            } else {
                var cause = thrown instanceof CompletionException && thrown.getCause() != null ? thrown.getCause() : thrown;
                out.completeExceptionally(cause instanceof EngineException known ? known : dataFailure(PlainCause.text(cause), PlainCause.of(cause)));
            }
        });
        return out;
    }

    /** When the running instance was loaded. Any thread. */
    public LoadTimes times() {
        return times;
    }

    // ---- inside ----

    private static PaperPreparedJar own(PreparedJar p) {
        if (p instanceof PaperPreparedJar jar) return jar;
        throw new IllegalArgumentException("not a jar that this engine prepared: " + p);
    }

    private Plugin find(PluginId id) throws EngineException {
        Plugin plugin;
        try {
            plugin = server.find(id);
        } catch (RuntimeException | LinkageError e) {
            throw intact(id, PlainCause.text(e), PlainCause.of(e));
        }
        if (plugin == null) throw intact(id, texts.apply(EngineProblem.NOT_LISTED, List.of(id.name())), null);
        return plugin;
    }

    /**
     * A plugin that was enabled gives a ticket with its loaders; an entry that was disabled already is dropped as
     * thoroughly, but its loaders were let go when it was disabled, so its ticket is empty.
     */
    private UnloadTicket takeDown(PluginId id, Plugin plugin, CleanSteps.Mode mode, StepRecorder rec) throws EngineException {
        TargetRef target;
        String version;
        Path jar;
        boolean enabled;
        try {
            target = new TargetRef(plugin.getPluginMeta(), plugin, finder.find(plugin.getPluginMeta(), plugin, null));
            version = plugin.getPluginMeta().getVersion();
            jar = server.jar(plugin);
            enabled = plugin.isEnabled();
            state.begin();
            state.ranFrom(jar);
            data.ifPresent(reloader -> reloader.takenDown(jar));
        } catch (RuntimeException | LinkageError e) {
            throw intact(id, PlainCause.text(e), PlainCause.of(e));
        }
        Unloader.Down down;
        try {
            down = unloader.take(id, target, mode, null, trace.watch(rec), state);
        } catch (RuntimeException | Error e) {
            throw new EngineException(Step.CLEAN, id, leftOf(plugin), Optional.empty(), List.of(), PlainCause.text(e), PlainCause.of(e));
        }
        times.gone(id);
        var ticket = new UnloadTicket(id, version, jar, enabled ? down.loaders() : List.of(), enabled ? down.report().counts() : List.of(), down.residues());
        var stays = mode.keepsEntry();
        if (down.report().fatal() || down.listed() != stays) {
            var failed = down.report().failures().stream().filter(f -> f.fatal()).map(f -> f.message()).findFirst();
            throw new EngineException(failed.isPresent() ? Step.CLEAN : Step.VERIFY_CLEAN, id, down.listed() ? Left.DISABLED_LISTED : Left.REMOVED,
                Optional.of(ticket), down.residues(), failed.orElseGet(() -> text.apply(Reason.of(MessageKey.FAILURE_STILL_LISTED, id.name()))), null);
        }
        return ticket;
    }

    /** INTACT only for a plugin that still runs. */
    private Left leftOf(Plugin plugin) {
        if (!server.listed(plugin)) return Left.REMOVED;
        return plugin.isEnabled() ? Left.INTACT : Left.DISABLED_LISTED;
    }

    private EngineException intact(PluginId id, String message, PlainCause cause) {
        return new EngineException(Step.PLAN, id, Left.INTACT, Optional.empty(), List.of(), message, cause);
    }

    private static EngineException dataFailure(String message, PlainCause cause) {
        return new EngineException(Step.DATA, PluginId.OPERATION, Left.INTACT, Optional.empty(), List.of(), message, cause);
    }

    private void main() {
        if (!tasks.onMain()) throw new IllegalStateException("the engine was called outside of a PlugManX main task");
    }
}
