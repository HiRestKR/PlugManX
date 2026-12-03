package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.clean.CleanReport;
import kr.hirest.plugman.paper.clean.Cleaner;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The end of an operation, F1 to F5 of the design, each part guarded: permission defaults, hidden entities, a second
 * sweep of the global scheduler, left command children, the command package's settling, the one resend, and the release
 * of the old instances. One tick later the global scheduler is swept once more, because a task of the target could still
 * have queued something in the tick of the unload, and the Bukkit scheduler is made to forget the cancellation, which
 * refers to the old plugin; only then are the targets let go. Children that could not be pruned
 * because a client tree was being built are tried again for at most a second. Main thread.
 */
final class OperationFinish {
    private static final int PRUNE_TICKS = 20;

    private final EngineServer server;
    private final OperationCommands commands;
    private final Tasks tasks;
    private final Function<Reason, String> text;
    private final EngineProblem.Texts texts;
    private final Consumer<String> problems;
    private final StepTrace trace;

    /**
     * @param problems where a part that failed is reported, as a finished line
     */
    OperationFinish(EngineServer server, OperationCommands commands, Tasks tasks, Function<Reason, String> text, EngineProblem.Texts texts,
                    Consumer<String> problems, StepTrace trace) {
        this.server = Objects.requireNonNull(server, "server");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.text = Objects.requireNonNull(text, "text");
        this.texts = Objects.requireNonNull(texts, "texts");
        this.problems = Objects.requireNonNull(problems, "problems");
        this.trace = Objects.requireNonNull(trace, "trace");
    }

    /** Ends the operation. Outside of one, that is when nothing was changed, it does nothing and reports nothing. */
    FinishReport run(OperationState state) {
        var taken = state.taken();
        var report = new CleanReport[]{CleanReport.empty()};
        var resent = new OperationCommands.Resent[]{new OperationCommands.Resent(0, 0)};
        try {
            if (state.permissionsChanged()) guard("permissions", server::recalculatePermissions);
            for (var one : taken) {
                guard("hidden-entities", () -> {
                    var done = new Cleaner(one.work().finish(), text).run(one.target());
                    report[0] = report[0].plus(done);
                    for (var failure : done.failures()) failed(failure.step(), failure.message());
                    done.residues().forEach(problems);
                });
                guard("tasks", () -> one.work().sweep());
            }
            var left = prune(taken.stream().filter(one -> one.work().prunePending()).toList());
            if (state.active()) guard("recipes", server::refreshRecipes);
            if (state.active()) guard("commands", commands::settle);
            if (state.resendNeeded()) guard("resend", () -> resent[0] = commands.resend());
            later(taken, left);
        } finally {
            if (state.active()) guard("ledger", commands::endOperation);
            state.close();
        }
        return new FinishReport(report[0].counts(), resent[0].planned(), resent[0].skipped());
    }

    private void later(List<OperationState.Taken> taken, List<OperationState.Taken> left) {
        if (taken.isEmpty()) return;
        next(() -> {
            for (var one : taken) guard("tasks", () -> one.work().sweep());
            guard("tasks", server::releaseScheduler);
            pruneLater(left, PRUNE_TICKS);
            trace.flush(tasks);
        }, () -> {
            for (var one : taken) guard("tasks", () -> one.work().sweep());
        });
    }

    private void pruneLater(List<OperationState.Taken> left, int ticks) {
        var still = prune(left);
        if (still.isEmpty()) return;
        if (ticks == 0) {
            for (var one : still) problems.accept(texts.apply(EngineProblem.CHILDREN_KEPT, List.of(one.target().name())));
            return;
        }
        next(() -> pruneLater(still, ticks - 1), () -> {
        });
    }

    private List<OperationState.Taken> prune(List<OperationState.Taken> pending) {
        var still = new ArrayList<OperationState.Taken>();
        for (var one : pending) {
            guard("commands", () -> {
                if (one.work().prune()) still.add(one);
            });
        }
        return still;
    }

    /** In the next tick; at once and reduced when PlugManX is being disabled and no task can be queued. */
    private void next(Runnable task, Runnable closing) {
        try {
            tasks.main(task);
        } catch (RuntimeException closed) {
            closing.run();
        }
    }

    private void guard(String part, Runnable work) {
        try (var time = trace.enter(Step.FINISH, part, PluginId.OPERATION)) {
            work.run();
        } catch (RuntimeException | LinkageError e) {
            failed(part, PlainCause.text(e));
        }
    }

    private void failed(String part, String cause) {
        problems.accept(text.apply(Reason.of(MessageKey.RESIDUE_STEP_FAILED, part, cause)));
    }
}
