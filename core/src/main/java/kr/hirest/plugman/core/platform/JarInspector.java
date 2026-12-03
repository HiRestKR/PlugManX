package kr.hirest.plugman.core.platform;

import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginInfo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Reads jars. Never on the main thread, and never loads a plugin class.
 */
public interface JarInspector {
    /**
     * @throws IOException the file cannot be read or is not a plugin
     */
    JarDescriptor descriptor(Path jar) throws IOException;

    /**
     * @param running the running instance that the jar would replace
     * @throws IOException the file cannot be read or is not a plugin
     */
    List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException;
}
