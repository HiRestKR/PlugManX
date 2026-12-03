package kr.hirest.plugman.core.plan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * What the fingerprint remembers of a jar: file name, size and modification time, never the folder. A jar that is moved
 * from the update folder into the plugins folder keeps its stamp. A file that is gone has size and time -1.
 */
record JarStamp(String fileName, long size, long modified) {
    /**
     * Reads the file attributes: call it off the main thread, or for a few files only.
     */
    static JarStamp of(Path jar) {
        var name = jar.getFileName().toString();
        try {
            var attributes = Files.readAttributes(jar, BasicFileAttributes.class);
            return new JarStamp(name, attributes.size(), attributes.lastModifiedTime().toMillis());
        } catch (IOException | RuntimeException e) {
            return new JarStamp(name, -1, -1);
        }
    }

    String text() {
        return fileName + "|" + size + "|" + modified;
    }
}
