package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.entrypoint.classloader.group.LockingClassLoaderGroup;
import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.entrypoint.classloader.group.StaticPluginClassLoaderGroup;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import kr.hirest.plugman.paper.check.ClassLoaderInternals;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * The server's static class loader groups of paper plugins keep their loaders in a plain list, so a class lookup from
 * another thread during a load or unload throws {@code ConcurrentModificationException} (06 A15, spike S11). This
 * replaces the list of every such group by a copy-on-write copy. Called when PlugManX enables and after every load of a
 * paper plugin, because a new group has a plain list again. Safe to repeat. Optional: without the member the call throws
 * {@code MissingInternalException} and the engine adds a risk line. Main thread.
 */
public final class ClassLoaderGroups {
    private final ClassLoaderInternals internals;
    private final Supplier<? extends Collection<?>> groups;

    /**
     * @param groups the server's groups, each possibly wrapped in a locking group
     */
    public ClassLoaderGroups(ClassLoaderInternals internals, Supplier<? extends Collection<?>> groups) {
        this.internals = Objects.requireNonNull(internals, "internals");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    /** The groups of the server's own storage. */
    public static ClassLoaderGroups live(ClassLoaderInternals internals) {
        return new ClassLoaderGroups(internals, () -> ((PaperPluginClassLoaderStorage) PaperClassLoaderStorage.instance()).getGroups());
    }

    /**
     * @return how many groups were changed now
     */
    public int makeConcurrent() {
        var changed = 0;
        for (var group : List.copyOf(groups.get())) {
            var inner = group instanceof LockingClassLoaderGroup locking ? locking.getParent() : group;
            if (!(inner instanceof StaticPluginClassLoaderGroup fixed)) continue;
            var list = internals.groupLoaders(fixed);
            if (list instanceof CopyOnWriteArrayList<?>) continue;
            internals.groupLoaders(fixed, new CopyOnWriteArrayList<>(list));
            changed++;
        }
        return changed;
    }
}
