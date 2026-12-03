package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;

import java.util.Objects;

/**
 * The problems the engine names itself, each with its text in the message catalogue. What the proxy, the JDK or a plugin
 * throws is not listed: that text is passed on as it is.
 */
enum EngineProblem {
    DAMAGED_ENTRY(MessageKey.ENGINE_PROXY_DAMAGED_ENTRY),
    DIFFERENT_ID(MessageKey.ENGINE_PROXY_DIFFERENT_ID),
    UNREADABLE_DESCRIPTOR(MessageKey.ENGINE_PROXY_UNREADABLE_DESCRIPTOR),
    NOT_CLOSED(MessageKey.ENGINE_PROXY_NOT_CLOSED),
    NO_INSTANCE(MessageKey.ENGINE_PROXY_NO_INSTANCE),
    INTERRUPTED(MessageKey.ENGINE_PROXY_INTERRUPTED),
    NOT_LISTED(MessageKey.ENGINE_NOT_LISTED),
    ALREADY_DISABLED(MessageKey.ENGINE_ALREADY_DISABLED),
    NOT_A_PLUGIN(MessageKey.ENGINE_PROXY_NOT_A_PLUGIN),
    LOADER_STAYS(MessageKey.ENGINE_PROXY_LOADER_STAYS),
    NO_DATA_RELOAD(MessageKey.ENGINE_NO_DATA_RELOAD),
    CLOSED(MessageKey.ERROR_STOPPING);

    private final MessageKey key;

    EngineProblem(MessageKey key) {
        this.key = Objects.requireNonNull(key, "key");
    }

    Reason reason(String... args) {
        return Reason.of(key, (Object[]) args);
    }
}
