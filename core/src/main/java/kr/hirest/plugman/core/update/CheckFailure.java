package kr.hirest.plugman.core.update;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.util.Objects;

/**
 * Why one request of the update check did not give an answer. It becomes the cause inside an ERROR result: a
 * {@link Reason} when the catalogue has words for it, else plain technical text.
 */
final class CheckFailure extends Exception {
    private final transient Object detail;
    private final int status;

    private CheckFailure(Object detail, int status) {
        super(String.valueOf(detail));
        this.detail = Objects.requireNonNull(detail, "detail");
        this.status = status;
    }

    static CheckFailure http(int status) {
        return new CheckFailure(Reason.of(MessageKey.CHECK_HTTP, Integer.toString(status)), status);
    }

    static CheckFailure timeout() {
        return new CheckFailure(Reason.of(MessageKey.CHECK_TIMEOUT), 0);
    }

    static CheckFailure text(String detail) {
        return new CheckFailure(detail, 0);
    }

    static CheckFailure reason(MessageKey key, Object... args) {
        return new CheckFailure(Reason.of(key, args), 0);
    }

    /**
     * A String or a Reason, as {@code check.error} takes it.
     */
    Object argument() {
        return detail;
    }

    /**
     * The HTTP status, 0 when there was no response.
     */
    int status() {
        return status;
    }
}
