package kr.hirest.plugman.core.platform;

import java.nio.file.Path;

/**
 * A jar that is ready to be loaded. It is loaded or discarded exactly once.
 */
public interface PreparedJar {
    Path jar();

    JarDescriptor descriptor();
}
