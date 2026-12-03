package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;

import java.util.Collection;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

/**
 * Small helpers for the arguments of the planner's reasons. A reason itself is made with {@code Reason.of}.
 */
final class PlanReasons {
    private PlanReasons() {
    }

    /**
     * The message that names a feature; it takes no arguments, so it can be an argument of another reason.
     */
    static MessageKey feature(Feature feature) {
        return MessageKey.valueOf("FEATURE_" + feature.name());
    }

    /**
     * error.internal for a failure of something the planner called (K19). An Error is named by its class.
     */
    static Reason internal(Throwable failure) {
        var cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
        return Reason.of(MessageKey.ERROR_INTERNAL, text(cause));
    }

    /**
     * What a failure says of itself: an Error its class and message, anything else its message or else its class.
     */
    static String text(Throwable failure) {
        if (failure instanceof Error) return failure.getClass().getName() + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
        return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
    }

    static String names(Collection<PluginId> ids) {
        return ids.stream().map(PluginId::name).collect(Collectors.joining(", "));
    }
}
