package kr.hirest.plugman.core.platform;

import java.util.Objects;

/**
 * Proof that a plugin uses classes of another one. Package-level evidence is never exact.
 */
public record Link(String evidence, boolean exact) {
    public Link {
        Objects.requireNonNull(evidence, "evidence");
    }
}
