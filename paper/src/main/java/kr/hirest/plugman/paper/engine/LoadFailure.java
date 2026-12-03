package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.Step;

import java.util.List;
import java.util.Objects;

/**
 * A load stopped. Says in which step and at which point of it; the cause is a text copy, never the plugin's own
 * exception. What was already done is in the {@link LoadProgress}, which the engine cleans.
 */
final class LoadFailure extends Exception {
    private final transient Step step;
    private final String point;
    private final transient List<String> residues;

    LoadFailure(Step step, String point, String message, PlainCause cause) {
        this(step, point, message, cause, List.of());
    }

    LoadFailure(Step step, String point, String message, PlainCause cause, List<String> residues) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.step = Objects.requireNonNull(step, "step");
        this.point = Objects.requireNonNull(point, "point");
        this.residues = List.copyOf(residues);
    }

    /** What the failed point itself left behind, as finished lines. */
    List<String> residues() {
        return residues;
    }

    Step step() {
        return step;
    }

    /** The name of the activation point, for example {@code on-load}. */
    String point() {
        return point;
    }
}
