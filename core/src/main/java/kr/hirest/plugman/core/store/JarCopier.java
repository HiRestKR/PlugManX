package kr.hirest.plugman.core.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Copies a file through a digest and proves that the source did not change meanwhile. Off the main thread only.
 */
final class JarCopier {
    /**
     * @param part the copy, still under its temporary name
     */
    record Copied(Path part, String sha256, long size) {
    }

    /**
     * The source differs from what was expected, or changed while it was read.
     */
    static final class ChangedException extends IOException {
        ChangedException(String message) {
            super(message);
        }
    }

    private final JarStamp.Reader stamps;
    private final Runnable afterRead;

    /**
     * @param afterRead runs between the end of the copy and the second look at the source
     */
    JarCopier(JarStamp.Reader stamps, Runnable afterRead) {
        this.stamps = stamps;
        this.afterRead = afterRead;
    }

    /**
     * @param expected the stamp the source must have before and after; absent = it only has to be the same before and after
     * @throws ChangedException the source is not as expected or changed while it was read; no copy is left then
     */
    Copied copy(Path source, Optional<JarStamp> expected, Path part) throws IOException {
        try {
            var before = stamps.read(source);
            if (expected.isPresent() && !expected.get().equals(before)) throw new ChangedException(source + " is not as it was");
            var digest = digest();
            var size = 0L;
            try (var in = Files.newInputStream(source);
                 var out = FileChannel.open(part, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                var buffer = new byte[1 << 16];
                for (int read; (read = in.read(buffer)) > 0; ) {
                    digest.update(buffer, 0, read);
                    out.write(ByteBuffer.wrap(buffer, 0, read));
                    size += read;
                }
                out.force(true);
            }
            afterRead.run();
            var after = stamps.read(source);
            if (!after.equals(before) || size != before.size()) throw new ChangedException(source + " changed while it was copied");
            return new Copied(part, HexFormat.of().formatHex(digest.digest()), size);
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(part);
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
