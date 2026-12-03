package kr.hirest.plugman.core.util;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Hashes of files, in lower-case hex.
 */
public final class Hashes {
    private Hashes() {
    }

    public static String sha256(Path file) throws IOException {
        return hash(file, "SHA-256");
    }

    public static String sha512(Path file) throws IOException {
        return hash(file, "SHA-512");
    }

    private static String hash(Path file, String algorithm) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        try (var in = Files.newInputStream(file)) {
            var buffer = new byte[1 << 16];
            for (int read; (read = in.read(buffer)) > 0; ) digest.update(buffer, 0, read);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
