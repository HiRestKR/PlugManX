package kr.hirest.plugman.core.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Pattern;

/**
 * File work that never leaves a half-written file behind.
 */
public final class Files2 {
    /**
     * The end of the name of every temporary file {@link #writeUnique} makes: {@code .<time>-<number>.tmp}, lower
     * case. What a crash leaves behind can be recognised by it.
     */
    public static final Pattern UNIQUE_TEMP_SUFFIX = Pattern.compile("\\.[0-9a-z]+-[0-9a-z]+\\.tmp");

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final AtomicLong TEMPS = new AtomicLong();
    private static final Object MOVES = new Object();

    private Files2() {
    }

    /**
     * Writes to {@code <name>.tmp} next to the target, then moves it over the target in one step. When this fails,
     * the target is as it was and the temporary file is gone. A symbolic link stays a link. Two writes to one target
     * at the same time share the temporary file; callers that can overlap use {@link #writeUnique}.
     */
    public static void write(Path target, byte[] content) throws IOException {
        write(target, content, ".tmp");
    }

    /**
     * Like {@link #write(Path, byte[])}, but the temporary file has a name of its own for every call, so writes that
     * overlap each leave a whole file and the later move wins.
     */
    public static void writeUnique(Path target, byte[] content) throws IOException {
        write(target, content, "." + Long.toUnsignedString(System.nanoTime(), 36) + "-" + Long.toString(TEMPS.incrementAndGet(), 36) + ".tmp");
    }

    public static void writeUnique(Path target, String content) throws IOException {
        writeUnique(target, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void write(Path target, byte[] content, String tempSuffix) throws IOException {
        var file = Files.isSymbolicLink(target) ? target.toRealPath() : target.toAbsolutePath();
        Files.createDirectories(file.getParent());
        var temp = file.resolveSibling(file.getFileName() + tempSuffix);
        var channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        try {
            try (channel) {
                var buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            move(temp, file);
        } catch (IOException | RuntimeException | Error e) {
            deleteAfter(e, temp);
            throw e;
        }
    }

    /**
     * Windows refuses a move onto a target while another move onto it is running, or while a scanner has it open: the
     * first is kept apart by the lock, the second is over soon, so a refused move is tried again for up to half a second.
     */
    private static void move(Path temp, Path file) throws IOException {
        synchronized (MOVES) {
            for (var attempt = 1; ; attempt++) {
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (AccessDeniedException e) {
                    if (attempt == 10) throw e;
                    LockSupport.parkNanos(50_000_000L);
                }
            }
        }
    }

    public static void write(Path target, String content) throws IOException {
        write(target, content.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Copies the file to {@code <folder>/<file name>-<time>}, unless a backup with the same content is there already.
     *
     * @return the backup
     */
    public static Path backup(Path folder, Path file, Instant time) throws IOException {
        var name = file.getFileName().toString();
        if (Files.isDirectory(folder)) {
            try (var backups = Files.newDirectoryStream(folder, path -> path.getFileName().toString().startsWith(name + "-"))) {
                for (var backup : backups) {
                    if (Files.isRegularFile(backup) && Files.mismatch(backup, file) < 0) return backup;
                }
            } catch (DirectoryIteratorException e) {
                throw e.getCause();
            }
        }
        var backup = backupPath(folder, name, time);
        try {
            Files.copy(file, backup);
        } catch (IOException | RuntimeException | Error e) {
            deleteAfter(e, backup);
            throw e;
        }
        return backup;
    }

    private static void deleteAfter(Throwable failure, Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            failure.addSuppressed(e);
        }
    }

    /**
     * A path {@code <folder>/<name>-<time>} where nothing is yet. Creates the folder.
     */
    public static Path backupPath(Path folder, String name, Instant time) throws IOException {
        Files.createDirectories(folder);
        var base = name + "-" + STAMP.format(time.atZone(ZoneId.systemDefault()));
        var path = folder.resolve(base);
        for (var n = 2; Files.exists(path); n++) path = folder.resolve(base + "-" + n);
        return path;
    }
}
