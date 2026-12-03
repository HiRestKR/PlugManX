package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.paper.engine.TargetRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Runs the steps of an unload in the order given, each in its own try/catch, so one broken step never hides the
 * others. The step list is data: the engine builds it per operation (a disable leaves out the plugin list step;
 * command and help steps of another package slot in). Main thread, like every step.
 */
public final class Cleaner {
    private static final Scope UNTIMED = () -> {
    };

    private final List<CleanStep> steps;
    private final Function<Reason, String> text;
    private final Function<String, Scope> timer;

    /**
     * @param text turns a residue reason into the finished line, normally {@code Messages::plain}
     */
    public Cleaner(List<? extends CleanStep> steps, Function<Reason, String> text) {
        this(steps, text, name -> UNTIMED);
    }

    /**
     * @param timer opened with the name of each step
     */
    public Cleaner(List<? extends CleanStep> steps, Function<Reason, String> text, Function<String, Scope> timer) {
        this.steps = List.copyOf(steps);
        this.text = Objects.requireNonNull(text, "text");
        this.timer = Objects.requireNonNull(timer, "timer");
    }

    public List<String> stepNames() {
        return steps.stream().map(CleanStep::name).toList();
    }

    /** Never throws for a step: a Throwable of a step becomes a {@link StepFailure} and the run goes on. */
    public CleanReport run(TargetRef target) {
        var run = new CleanRun(target);
        var failures = new ArrayList<StepFailure>();
        for (var step : steps) {
            try (var time = timer.apply(step.name())) {
                step.run(run);
            } catch (Throwable thrown) {
                if (thrown instanceof InterruptedException) Thread.currentThread().interrupt();
                failures.add(StepFailure.of(step.name(), thrown, step.fatal()));
            }
        }
        return new CleanReport(run.counts(), failures, run.residues(text));
    }
}
