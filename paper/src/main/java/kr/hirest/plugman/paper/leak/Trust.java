package kr.hirest.plugman.paper.leak;

import org.bukkit.Bukkit;

/**
 * Which classes are the server's or the JDK's, as opposed to a plugin's or a library's. Code of the server and the JDK may
 * be called by the probe; code that a plugin or a library defines may not, because it may block, fail, or ask other
 * class loaders for classes. A class counts as the server's when its loader is the loader of the Bukkit API or one of its
 * parents (the boot, platform and application loaders).
 */
final class Trust {
    private static final ClassLoader SERVER = Bukkit.class.getClassLoader();

    private Trust() {
    }

    /** The loader of the server itself. */
    static ClassLoader serverLoader() {
        return SERVER;
    }

    static boolean server(Class<?> type) {
        return server(type.getClassLoader());
    }

    static boolean server(ClassLoader loader) {
        if (loader == null || loader == SERVER) return true;
        for (var parent = SERVER == null ? null : SERVER.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == loader) return true;
        }
        return false;
    }
}
