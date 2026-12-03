package kr.hirest.plugman.core.platform;

import java.io.IOException;

/**
 * A jar that was read in full and is no usable plugin, for a reason that lies in the jar and will not change until the file
 * does: the descriptor is illegal, it is the spark plugin that the server skips, the jar is too large to inspect. The message
 * is the parser's own text and is shown to the user; the result may be cached by the file stamp. Other {@link IOException}s
 * mean that the file could not be read, which may be a passing problem.
 */
public final class InvalidPluginException extends IOException {
    public InvalidPluginException(String message) {
        super(message);
    }

    public InvalidPluginException(String message, Throwable cause) {
        super(message, cause);
    }
}
