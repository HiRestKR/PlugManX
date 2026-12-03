package kr.hirest.plugman.core.store;

import kr.hirest.plugman.core.model.MessageKey;

import java.util.Objects;
import java.util.Optional;

/**
 * Answer of {@link JarStore#captureRunning}: the stored jar, or the {@code reason.*} key that says why nothing was kept.
 */
public record Capture(Optional<StoredJar> stored, Optional<MessageKey> skipped) {
    public Capture {
        Objects.requireNonNull(stored, "stored");
        Objects.requireNonNull(skipped, "skipped");
    }

    static Capture of(StoredJar jar) {
        return new Capture(Optional.of(jar), Optional.empty());
    }

    static Capture skipped(MessageKey reason) {
        return new Capture(Optional.empty(), Optional.of(reason));
    }
}
