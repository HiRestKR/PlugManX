package kr.hirest.plugman.velocity.probe;

import kr.hirest.plugman.core.platform.UnloadTicket;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/**
 * The class loaders of one ticket that are still alive, held strongly. An instance lives on the stack of one probe call
 * and is never stored: that is what keeps the probe from becoming a holder itself. Questions are answered by identity
 * of the loader that defined a class, so lambdas, proxies and hidden classes made there count too.
 */
final class LoaderSet {
    private final ClassLoader[] loaders;
    private final String name;

    private LoaderSet(ClassLoader[] loaders, String name) {
        this.loaders = loaders;
        this.name = name;
    }

    static LoaderSet of(UnloadTicket ticket) {
        var alive = new ArrayList<ClassLoader>();
        for (var reference : ticket.loaders()) {
            var loader = reference.get();
            if (loader != null) alive.add(loader);
        }
        return new LoaderSet(alive.toArray(new ClassLoader[0]), ticket.id().name());
    }

    /** A set that owns nothing, for a look at the server without a target. */
    static LoaderSet none() {
        return new LoaderSet(new ClassLoader[0], "");
    }

    /** The name of the plugin that was unloaded, from the ticket. */
    String name() {
        return name;
    }

    /** The names of the old loaders that have one; a loader class of a plugin is not asked. */
    Set<String> loaderNames() {
        var out = new HashSet<String>();
        for (var loader : loaders) {
            if (Trust.server(loader.getClass()) && loader.getName() != null) out.add(loader.getName());
        }
        return out;
    }

    boolean isEmpty() {
        return loaders.length == 0;
    }

    boolean owns(ClassLoader candidate) {
        if (candidate == null) return false;
        for (var own : loaders) if (own == candidate) return true;
        return false;
    }

    boolean ownsClass(Class<?> type) {
        return type != null && owns(type.getClassLoader());
    }

    boolean ownsObject(Object x) {
        return x != null && ownsClass(x.getClass());
    }
}
