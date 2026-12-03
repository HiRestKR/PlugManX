package kr.hirest.plugman.core.plan;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A stored copy of a running jar: the SHA-256 of its content and the file it was copied from.
 */
public record StoredInfo(String sha256, Path origin) {
    public StoredInfo {
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(origin, "origin");
    }
}
