package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Loads plugins, whole or in two phases (K30), and takes back what did not become a running plugin. It holds the progress
 * of every plugin that is begun, from {@link #begin} to {@link #complete} or {@link #withdraw}; core ends each in the same
 * main task, and {@link #release} is for what it lost. Main thread.
 */
final class Loads {
    /** Steps whose failure means that the name may still be taken. */
    private static final Set<String> ENTRY = Set.of("providers", "plugin-list", "dependency-tree");

    private record Begun(LoadProgress progress, PaperPreparedJar jar, OpOptions options) {
    }

    /** {@code residues} hold those of the ticket too; {@code stuck}: the name may still be taken. */
    private record Undone(Optional<UnloadTicket> ticket, List<String> residues, boolean listed, boolean stuck, Optional<String> failure) {
    }

    private final PluginActivator activator;
    private final Unloader unloader;
    private final ProviderBuilder builder;
    private final OperationState state;
    private final PluginEngine.Parts parts;
    private final Map<PluginId, Begun> begun = new LinkedHashMap<>();

    Loads(PluginActivator activator, Unloader unloader, ProviderBuilder builder, OperationState state, PluginEngine.Parts parts) {
        this.activator = Objects.requireNonNull(activator, "activator");
        this.unloader = Objects.requireNonNull(unloader, "unloader");
        this.builder = Objects.requireNonNull(builder, "builder");
        this.state = Objects.requireNonNull(state, "state");
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    LoadedPlugin load(PaperPreparedJar jar, OpOptions o, StepRecorder rec) throws EngineException {
        var progress = new LoadProgress(jar.descriptor(), jar.take());
        run(progress, jar, Step.LOAD, rec, () -> {
            state.begin();
            activator.activate(progress, o, parts.trace().watch(rec));
        });
        return loaded(progress, jar);
    }

    void begin(PaperPreparedJar jar, OpOptions o, StepRecorder rec) throws EngineException {
        var progress = new LoadProgress(jar.descriptor(), jar.take());
        var peers = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        for (var other : begun.values()) peers.add(other.progress().plugin());
        run(progress, jar, Step.LOAD, rec, () -> {
            state.begin();
            activator.begin(progress, o, peers, parts.trace().watch(rec));
        });
        begun.put(progress.id(), new Begun(progress, jar, o));
    }

    LoadedPlugin complete(PluginId id, StepRecorder rec) throws EngineException {
        var one = take(id);
        run(one.progress(), one.jar(), Step.ENABLE, rec, () -> activator.complete(one.progress(), one.options(), parts.trace().watch(rec)));
        return loaded(one.progress(), one.jar());
    }

    boolean begun(PluginId id) {
        return begun.containsKey(id);
    }

    UnloadTicket withdraw(PluginId id, boolean keepListed, StepRecorder rec) throws EngineException {
        var one = take(id);
        var undone = undo(one.progress(), one.jar(), keepListed ? CleanSteps.Mode.FAILED_LOAD_LISTED : CleanSteps.Mode.FAILED_LOAD, List.of(), rec, true);
        if (undone.ticket().isPresent() && !undone.stuck() && undone.listed() == keepListed) {
            var ticket = undone.ticket().get();
            return new UnloadTicket(ticket.id(), ticket.version(), ticket.jar(), ticket.loaders(), ticket.cleaned(), undone.residues());
        }
        var left = undone.stuck() || undone.listed() ? Left.DISABLED_LISTED : Left.REMOVED;
        throw new EngineException(Step.CLEAN, id, left, undone.ticket(), undone.residues(),
            undone.failure().orElseGet(() -> text(Reason.of(MessageKey.FAILURE_STILL_LISTED, id.name()))), null);
    }

    /**
     * Takes down what is still begun when the operation ends, the last one first.
     *
     * @return a line for each, and what it left
     */
    List<String> release(StepRecorder rec) {
        var lines = new ArrayList<String>();
        for (var id : List.copyOf(begun.keySet()).reversed()) {
            var one = take(id);
            lines.add(text(Reason.of(MessageKey.RESIDUE_BEGUN, id.name())));
            lines.addAll(undo(one.progress(), one.jar(), CleanSteps.Mode.FAILED_LOAD, List.of(), rec, false).residues());
        }
        return lines;
    }

    // ---- inside ----

    private interface Phase {
        void run() throws LoadFailure;
    }

    private Begun take(PluginId id) {
        var one = begun.remove(id);
        if (one == null) throw new IllegalStateException(id + " is not begun");
        return one;
    }

    private void run(LoadProgress progress, PaperPreparedJar jar, Step step, StepRecorder rec, Phase phase) throws EngineException {
        try {
            phase.run();
        } catch (LoadFailure failure) {
            throw failed(progress, jar, failure.step(), failure.getMessage(), failure.getCause(), failure.residues(), rec);
        } catch (RuntimeException | Error e) {
            throw failed(progress, jar, step, PlainCause.text(e), PlainCause.of(e), List.of(), rec);
        }
    }

    private EngineException failed(LoadProgress progress, PaperPreparedJar jar, Step step, String message, Throwable cause, List<String> known, StepRecorder rec) {
        var undone = undo(progress, jar, CleanSteps.Mode.FAILED_LOAD, known, rec, false);
        return new EngineException(step, progress.id(), undone.stuck() ? Left.DISABLED_LISTED : Left.REMOVED, undone.ticket(), undone.residues(), message, cause);
    }

    private LoadedPlugin loaded(LoadProgress progress, PaperPreparedJar jar) {
        parts.times().loaded(progress.id());
        try {
            parts.listener().loaded(progress.id(), progress.contents().file(), progress.contents().classNames(), progress.target(parts.finder()).loaders());
        } catch (RuntimeException | LinkageError e) {
            parts.problems().accept(text(Reason.of(MessageKey.RESIDUE_STEP_FAILED, MessageKey.CLEAN_CLASS_INDEX, PlainCause.text(e))));
        }
        return new LoadedPlugin(progress.id(), jar.jar(), progress.notApplied(), progress.displaced());
    }

    /**
     * Takes back what a load has done so far. Before the first change there is nothing to take back, and the cleaning
     * must not run: the server may hold another plugin of this name. What cannot be taken out of the server's lists is
     * left to core as a dead entry (K4).
     *
     * @param counted the counts go into the ticket; else to the recorder, because no ticket of a failed load carries them
     */
    private Undone undo(LoadProgress progress, PaperPreparedJar jar, CleanSteps.Mode mode, List<String> known, StepRecorder rec, boolean counted) {
        var residues = new ArrayList<>(known);
        // Nothing takes a forced registry entry out again, so the user must hear of it although the load failed.
        for (var finding : progress.notApplied()) {
            if (finding.feature() == Feature.REGISTRY && finding.support() == Support.FORCE_ONLY) residues.add(finding.evidence());
        }
        Optional<UnloadTicket> ticket = Optional.empty();
        Optional<String> failure = Optional.empty();
        var listed = false;
        var stuck = false;
        if (progress.touched()) {
            try {
                var down = unloader.take(progress.id(), progress.target(parts.finder()), mode, progress, parts.trace().watch(rec), state);
                if (!counted) for (var count : down.report().counts()) rec.clean(count.what(), count.count());
                residues.addAll(down.residues());
                listed = down.listed();
                stuck = listed && !mode.keepsEntry() || down.report().failures().stream().anyMatch(failed -> ENTRY.contains(failed.step()));
                if (listed && !mode.keepsEntry()) residues.add(text(Reason.of(MessageKey.FAILURE_STILL_LISTED, progress.id().name())));
                ticket = Optional.of(new UnloadTicket(progress.id(), jar.descriptor().version(), jar.jar(), down.loaders(),
                    counted ? down.report().counts() : List.of(), down.residues()));
            } catch (RuntimeException | Error e) {
                failure = Optional.of(PlainCause.text(e));
                residues.add(text(Reason.of(MessageKey.RESIDUE_STEP_FAILED, MessageKey.STEP_ROLLBACK, PlainCause.text(e))));
                listed = stuck = progress.plugin() != null && parts.server().listed(progress.plugin());
            }
        }
        for (var late : progress.contents().close(builder)) {
            residues.add(text(Reason.of(MessageKey.RESIDUE_CLOSE, jar.jar().getFileName().toString(), PlainCause.text(late))));
        }
        return new Undone(ticket, residues, listed, stuck, failure);
    }

    private String text(Reason reason) {
        return parts.text().apply(reason);
    }
}
