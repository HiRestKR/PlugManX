package kr.hirest.plugman.velocity.probe;

import java.util.List;
import java.util.Map;

/** What the deep probe reads of the proxy. Called on the probe's own thread; nothing is kept. */
interface ProxyView {
    /** The live platform threads. */
    List<Thread> threads();

    /** The class loaders of the loaded plugins by id. */
    Map<String, ClassLoader> pluginLoaders();

    /** Where the walk starts. */
    List<WalkRoot> walkRoots();
}
