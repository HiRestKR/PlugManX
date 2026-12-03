package kr.hirest.plugman.core.config;

import kr.hirest.plugman.core.model.Reason;

import java.util.Objects;
import java.util.Optional;

/**
 * The config at one moment.
 *
 * @param values     the last good values; the bundled ones when there are none
 * @param generation changes whenever the values may have changed; part of the plan fingerprint
 * @param blocked    why no operation may run: the config could not be read since the start
 */
public record ConfigSnapshot(ConfigValues values, long generation, Optional<Reason> blocked) {
    public ConfigSnapshot {
        Objects.requireNonNull(values, "values");
        Objects.requireNonNull(blocked, "blocked");
    }
}
