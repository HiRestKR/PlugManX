package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** The engine of a proxy whose internals are not the known ones: it refuses everything and touches nothing. Any thread. */
final class ClosedEngine implements Engine {
    private final Supplier<String> why;

    ClosedEngine(Supplier<String> why) {
        this.why = why;
    }

    @Override
    public CompletableFuture<PreparedJar> prepare(Path jar, OpOptions o) {
        return CompletableFuture.failedFuture(refused(Step.PREPARE, PluginId.OPERATION));
    }

    @Override
    public void discard(PreparedJar p) {
        throw new IllegalArgumentException("not a jar that this engine prepared: " + p);
    }

    @Override
    public UnloadTicket unload(PluginId id, StepRecorder rec) throws EngineException {
        throw refused(Step.PLAN, id);
    }

    @Override
    public boolean quiet(PluginId id) {
        return true;
    }

    @Override
    public LoadedPlugin load(PreparedJar p, OpOptions o, StepRecorder rec) {
        throw new IllegalArgumentException("not a jar that this engine prepared: " + p);
    }

    @Override
    public UnloadTicket disable(PluginId id, StepRecorder rec) throws EngineException {
        throw refused(Step.PLAN, id);
    }

    @Override
    public FinishReport finishOperation(StepRecorder rec) {
        return new FinishReport(List.of(), 0, 0);
    }

    @Override
    public CompletableFuture<List<CleanCount>> dataReload(StepRecorder rec) {
        return CompletableFuture.failedFuture(refused(Step.DATA, PluginId.OPERATION));
    }

    private EngineException refused(Step step, PluginId id) {
        return new EngineException(step, id, Left.INTACT, Optional.empty(), List.of(), why.get(), null);
    }
}
