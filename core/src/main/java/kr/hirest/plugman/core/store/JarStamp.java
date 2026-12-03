package kr.hirest.plugman.core.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

/**
 * What a jar file looked like at one moment: size, modification time, change time and file key (contract rule 7).
 * Change time is {@code unix:ctime} where the file system has it, the creation time otherwise; the file key is null on
 * Windows. A tool that keeps the modification time of an uploaded jar still changes the change time or the file key.
 *
 * <p>Limit: on Windows a replaced file can keep its creation time (and has no file key), so an upload that keeps size and
 * modification time is not noticed there. On Linux the file key and ctime show it.
 */
public record JarStamp(long size, FileTime modified, FileTime changed, Object fileKey) {
    /**
     * Reads a stamp. Tests replace it to fake the attributes of a file system.
     */
    @FunctionalInterface
    public interface Reader {
        JarStamp read(Path jar) throws IOException;
    }

    /**
     * One stat call.
     *
     * @throws IOException not readable or not a regular file
     */
    public static JarStamp read(Path jar) throws IOException {
        var attributes = Files.readAttributes(jar, BasicFileAttributes.class);
        if (!attributes.isRegularFile()) throw new IOException(jar + " is not a file");
        return new JarStamp(attributes.size(), attributes.lastModifiedTime(), changeTime(jar, attributes), attributes.fileKey());
    }

    private static FileTime changeTime(Path jar, BasicFileAttributes attributes) {
        try {
            if (Files.getAttribute(jar, "unix:ctime") instanceof FileTime time) return time;
        } catch (UnsupportedOperationException | IllegalArgumentException | IOException e) {
            // no unix view on this file system: the creation time stands in
        }
        return attributes.creationTime();
    }
}
