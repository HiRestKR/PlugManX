package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionException;

/**
 * A failed engine call as core sees it. Anything that is not an {@link EngineException} (a defect of the engine, an Error,
 * a null answer) counts as {@link Left#DISABLED_LISTED}: the plugin may still be listed, which core checks before it
 * loads anything.
 */
record Fault(Step step, PluginId id, Left left, Optional<UnloadTicket> ticket, List<String> residues, String message) {
    static Fault of(EngineException e) {
        return new Fault(e.step(), e.id(), e.left(), e.ticket(), e.residues(), text(e));
    }

    static Fault unknown(Step step, PluginId id, Throwable cause) {
        return new Fault(step, id, Left.DISABLED_LISTED, Optional.empty(), List.of(), text(cause));
    }

    /**
     * The message of the cause; an Error or an exception without message is named by its class.
     */
    static String text(Throwable t) {
        var cause = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        var message = cause.getMessage();
        if (message == null) return cause.getClass().getName();
        return cause instanceof Error ? cause.getClass().getName() + ": " + message : message;
    }
}
