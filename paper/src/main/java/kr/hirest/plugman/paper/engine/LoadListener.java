package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;

import java.util.List;
import java.util.jar.JarFile;

/** Told about every load that succeeded, for the class index. Main thread; must not keep the loaders. */
public interface LoadListener {
    /**
     * @param jar        the open jar file that the plugin's loader reads
     * @param jarClasses its class names, read during the prepare
     * @param loaders    the plugin loader and the loader of its libraries
     */
    void loaded(PluginId id, JarFile jar, List<String> jarClasses, List<ClassLoader> loaders);
}
