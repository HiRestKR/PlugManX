package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.ProxyPhase;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * The engine of the proxy. Every call but {@link #prepare} is made on the engine thread, which is the only thread that
 * changes plugins; plugin code runs on the executor of its own plugin. Holds no plugin between operations, except the one
 * whose init is still running. Make it once per proxy, before another plugin can register a packet.
 */
public final class VelocityEngine implements Engine {
    private final EngineEnv env;
    private final PluginInfos infos;
    private final CommandTrees trees;
    private final ClassNames names;
    private final LabelGuards guards;
    private final QuietWatch quiet = new QuietWatch();
    private final VelocityJarPreparer preparer;
    private final VelocityLoader loader;
    private final VelocityUnloader unloader;
    private AliasTable before;

    VelocityEngine(EngineEnv env, PluginInfos infos, ClassIndex index, Linkage linkage, JarInspector inspector, CommandTrees trees) {
        this.env = env;
        this.infos = infos;
        this.trees = trees;
        var plugins = env.internals().plugins();
        var server = env.server();
        var javaLoader = plugins.newLoader(server, env.plugins());
        var events = new TargetedEvents(env.internals().events(), server.getEventManager(), env.tasks());
        var permissions = new Permissions(env, events);
        var teardown = new Teardown(env, events, permissions);
        names = new ClassNames(index, server.getPluginManager(), plugins, env.tasks(), server.getClass().getClassLoader(),
            thrown -> env.notes().accept(PlainCause.text(thrown)));
        guards = new LabelGuards(env);
        preparer = new VelocityJarPreparer(env, javaLoader);
        loader = new VelocityLoader(env, javaLoader, events, permissions, teardown, guards);
        unloader = new VelocityUnloader(env, infos, linkage, inspector, names, events, teardown, guards, quiet);
        var log = new CleanLog(env.text());
        env.cleaners().packets().snapshot(log);
        env.note(PluginId.OPERATION, log);
    }

    @Override
    public CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o) {
        var future = new CompletableFuture<PreparedJar>();
        try {
            env.tasks().async(() -> {
                try {
                    var start = System.nanoTime();
                    var prepared = preparer.prepare(jar);
                    env.debug().async(Step.PREPARE, prepared.descriptor().id(), start);
                    if (!future.complete(prepared)) preparer.discard(prepared);
                } catch (Throwable thrown) {
                    future.completeExceptionally(thrown);
                }
            });
        } catch (IllegalStateException closed) {
            future.completeExceptionally(new EngineException(Step.PREPARE, new PluginId(jar.getFileName().toString()), Left.INTACT,
                Optional.empty(), List.of(), env.problem(EngineProblem.CLOSED), PlainCause.of(closed)));
        }
        return future;
    }

    @Override
    public void discard(PreparedJar p) {
        preparer.discard(p);
    }

    @Override
    public UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
        touch();
        return unloader.unload(id, env.debug().around(rec));
    }

    @Override
    public boolean quiet(PluginId id) {
        return quiet.quiet(id);
    }

    @Override
    public LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) throws EngineException {
        var jar = VelocityJarPreparer.own(p);
        if (env.phase().get() != ProxyPhase.RUNNING) throw stopping(jar);
        touch();
        var loaded = loader.load(jar, o, env.debug().around(rec));
        infos.forget(loaded.id());
        infos.markLoaded(loaded.id(), Instant.now());
        names.refresh(loaded.id());
        return loaded;
    }

    @Override
    public UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
        touch();
        return unloader.disable(id, env.debug().around(rec));
    }

    @Override
    public FinishReport finishOperation(StepRecorder recorder) {
        var rec = env.debug().around(recorder);
        try (var scope = rec.enter(Step.FINISH, PluginId.OPERATION)) {
            var log = new CleanLog(env.text());
            guards.finish(log);
            quiet.clear();
            var changed = before != null && !before.equals(aliases());
            before = null;
            var sent = changed ? resend(rec) : new CommandTrees.Sent(0, 0);
            env.note(PluginId.OPERATION, log);
            return new FinishReport(log.counts(), sent.resent(), sent.skipped());
        }
    }

    /** What is sent is made on other threads; the engine only waits for it. */
    private CommandTrees.Sent resend(StepRecorder rec) {
        try (var wait = rec.waiting(Step.FINISH, PluginId.OPERATION)) {
            return trees.resend(env.server());
        }
    }

    /** The plugin would miss the shutdown events of the proxy, so it is not started; its jar is used up all the same (K4). */
    private EngineException stopping(VelocityPreparedJar jar) {
        var log = new CleanLog(env.text());
        Teardown.close(jar.take().loader(), jar.jar().getFileName().toString(), log);
        return new EngineException(Step.LOAD, jar.descriptor().id(), Left.REMOVED, Optional.empty(), log.residues(), env.problem(EngineProblem.CLOSED), null);
    }

    /** There is nothing like it on the proxy; core never asks. */
    @Override
    public CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec) {
        return CompletableFuture.failedFuture(new EngineException(Step.DATA, PluginId.OPERATION, Left.INTACT, Optional.empty(), List.of(),
            env.problem(EngineProblem.NO_DATA_RELOAD), null));
    }

    /** The first change of an operation: the command table to compare with at the end. */
    private void touch() {
        if (before == null) before = aliases();
    }

    private AliasTable aliases() {
        return AliasTable.now(env.internals().commands(), env.server().getCommandManager());
    }
}
