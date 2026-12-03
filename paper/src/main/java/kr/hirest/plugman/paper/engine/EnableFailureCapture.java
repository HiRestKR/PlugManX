package kr.hirest.plugman.paper.engine;

import java.util.Objects;
import java.util.Optional;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Catches why a plugin could not be enabled: the server logs that exception on its own logger and swallows it. While
 * open, a handler on the logger looks only for the server's two messages about this very plugin, written by the thread
 * that opened it; what a plugin logs itself, or another plugin that fails inside this one's enable, is not mistaken for
 * the cause. The exception is kept as text only. {@link #close()} takes the handler away.
 */
final class EnableFailureCapture implements AutoCloseable {
    private final Logger logger;
    private final Handler handler;
    private final Thread thread = Thread.currentThread();
    private volatile PlainCause cause;

    private EnableFailureCapture(Logger logger, String displayName) {
        this.logger = logger;
        var suffix = " enabling " + displayName + " (Is it up to date?)";
        handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                var message = record.getMessage();
                if (record.getThrown() == null || record.getLevel() != Level.SEVERE || message == null) return;
                if (Thread.currentThread() != thread || !Objects.equals(record.getLoggerName(), logger.getName())) return;
                if (message.startsWith("Error occurred ") && message.endsWith(suffix)) cause = PlainCause.of(record.getThrown());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
    }

    /**
     * @param logger      the server's logger
     * @param displayName {@code PluginMeta.getDisplayName()}, as the server writes it
     */
    static EnableFailureCapture open(Logger logger, String displayName) {
        var capture = new EnableFailureCapture(Objects.requireNonNull(logger, "logger"), Objects.requireNonNull(displayName, "displayName"));
        logger.addHandler(capture.handler);
        return capture;
    }

    /** The last cause the server wrote, if any. */
    Optional<PlainCause> cause() {
        return Optional.ofNullable(cause);
    }

    @Override
    public void close() {
        logger.removeHandler(handler);
    }
}
