package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.Reason;

import java.util.Optional;

/**
 * What planning and operations need to know about the config. Any thread. Use one snapshot for one decision.
 */
public interface ConfigState {
    ConfigSnapshot snapshot();

    default Optional<Reason> blocked() {
        return snapshot().blocked();
    }

    default long generation() {
        return snapshot().generation();
    }
}
