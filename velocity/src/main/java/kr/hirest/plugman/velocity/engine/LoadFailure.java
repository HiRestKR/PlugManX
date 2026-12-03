package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.Step;

/** A load cannot go on. The message is finished text and the cause a copy, so no class of the plugin is held. */
final class LoadFailure extends Exception {
    private final transient Step step;

    /** @param cause may be null */
    LoadFailure(Step step, String message, PlainCause cause) {
        super(message, cause);
        this.step = step;
    }

    Step step() {
        return step;
    }
}
