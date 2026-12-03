package kr.hirest.plugman.paper.clean;

import java.util.Objects;

/**
 * A step that threw, as text only: a plugin-defined exception class, its backtrace or its suppressed list would keep the
 * plugin's class loader alive for as long as a report is kept. {@code fatal} is the flag of the step
 * ({@link CleanStep#fatal()}): the plugin may still be listed or its name still taken.
 *
 * @param type   class name of the throwable
 * @param detail its message, empty when it has none
 * @param trace  stack text of the throwable and its causes, at most 40 frames
 */
public record StepFailure(String step, String type, String detail, String trace, boolean fatal) {
    private static final int FRAMES = 40;
    private static final int CAUSES = 6;

    public StepFailure {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(detail, "detail");
        Objects.requireNonNull(trace, "trace");
    }

    /** Takes the text out of the throwable and drops it. */
    public static StepFailure of(String step, Throwable cause, boolean fatal) {
        var trace = new StringBuilder();
        var frames = 0;
        var depth = 0;
        for (var t = cause; t != null && depth < CAUSES; t = t.getCause(), depth++) {
            if (depth > 0) trace.append("Caused by: ").append(t.getClass().getName()).append(": ").append(detailOf(t)).append('\n');
            for (var frame : t.getStackTrace()) {
                if (frames >= FRAMES) break;
                frames++;
                trace.append("\tat ").append(frame).append('\n');
            }
        }
        return new StepFailure(step, cause.getClass().getName(), detailOf(cause), trace.toString(), fatal);
    }

    /** {@code step: type: detail}, for logs and failure lines. */
    public String message() {
        return step + ": " + type + (detail.isEmpty() ? "" : ": " + detail);
    }

    private static String detailOf(Throwable thrown) {
        try {
            var text = thrown.getMessage();
            return text == null ? "" : text;
        } catch (Throwable broken) {
            return "(message unreadable)";
        }
    }
}
