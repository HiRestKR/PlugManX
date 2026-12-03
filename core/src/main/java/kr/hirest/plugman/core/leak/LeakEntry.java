package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.util.Copies;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A snapshot of one tracked unload, strings and numbers only.
 *
 * @param unloadedAt   when the tracker took the ticket, which is just after the unload
 * @param observed     for COLLECTED the time until the check that saw it gone, otherwise the time since the unload
 * @param holders      what the probes found, cheap ones first, at most 50
 * @param probed       true once a probe has finished for this entry
 * @param probeFailure the exception class of a probe that failed
 * @param watching     false once collected or after the last scheduled check
 */
public record LeakEntry(PluginId plugin, String version, Instant unloadedAt, Verdict verdict, Duration observed,
                        List<Holder> holders, boolean probed, Optional<String> probeFailure, boolean watching) {
    public LeakEntry {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(unloadedAt, "unloadedAt");
        Objects.requireNonNull(verdict, "verdict");
        Objects.requireNonNull(observed, "observed");
        holders = Copies.list(holders, "holders");
        Objects.requireNonNull(probeFailure, "probeFailure");
    }

    public long seconds() {
        return observed.toSeconds();
    }
}
