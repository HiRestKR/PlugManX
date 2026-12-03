package kr.hirest.plugman.velocity.probe;

import com.velocitypowered.api.proxy.ProxyServer;

/**
 * Which classes are the proxy's or the JDK's, as opposed to a plugin's. Code of the proxy and the JDK may be called by the
 * probe; code that a plugin defines may not, because it may block, fail, or ask other class loaders for classes. A class
 * counts as the proxy's when its loader is the loader of the proxy API or one of its parents.
 */
final class Trust {
    private static final ClassLoader PROXY = ProxyServer.class.getClassLoader();

    private Trust() {
    }

    /** The loader of the proxy itself. */
    static ClassLoader serverLoader() {
        return PROXY;
    }

    static boolean server(Class<?> type) {
        return server(type.getClassLoader());
    }

    static boolean server(ClassLoader loader) {
        if (loader == null || loader == PROXY) return true;
        for (var parent = PROXY == null ? null : PROXY.getParent(); parent != null; parent = parent.getParent()) {
            if (parent == loader) return true;
        }
        return false;
    }
}
