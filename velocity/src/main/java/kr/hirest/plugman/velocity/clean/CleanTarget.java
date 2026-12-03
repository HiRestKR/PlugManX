package kr.hirest.plugman.velocity.clean;

import com.velocitypowered.api.plugin.PluginContainer;

import java.lang.ref.WeakReference;
import java.lang.reflect.Member;
import java.util.Objects;

/**
 * The plugin that is being cleaned: its container, its instance and its class loader. Equality is identity, so a plugin's own
 * {@code equals} and {@code hashCode} are never called. A target lives for one unload; no cleaner keeps it, and the engine
 * must not keep it either. Any thread.
 */
public final class CleanTarget {
    private final PluginContainer container;
    private final Object instance;
    private final ClassLoader loader;
    private final String id;

    private CleanTarget(PluginContainer container, Object instance, ClassLoader loader) {
        this.container = container;
        this.instance = instance;
        this.loader = loader;
        id = container.getDescription().getId();
    }

    /**
     * @throws IllegalArgumentException the container has no plugin instance
     */
    public static CleanTarget of(PluginContainer container) {
        Objects.requireNonNull(container, "container");
        var instance = container.getInstance().orElseThrow(
            () -> new IllegalArgumentException(container.getDescription().getId() + " has no plugin instance"));
        return new CleanTarget(container, instance, instance.getClass().getClassLoader());
    }

    public PluginContainer container() {
        return container;
    }

    public Object instance() {
        return instance;
    }

    public ClassLoader loader() {
        return loader;
    }

    public String id() {
        return id;
    }

    /** Whether {@code plugin}, as a command meta or a task names it, is this plugin's instance or container. */
    public boolean holds(Object plugin) {
        return plugin != null && (plugin == container || plugin == instance);
    }

    /**
     * Whether the class of {@code object} (or the object itself when it is a class, or the declaring class of a member)
     * was defined by this plugin's class loader or by a loader below it (a plugin that runs its code in a child loader).
     * Never calls a method of {@code object}.
     */
    public boolean owns(Object object) {
        return ownedBy(loader, object);
    }

    /** Same test for a loader alone, for a pass that holds no target. */
    public static boolean ownedBy(ClassLoader loader, Object object) {
        if (object == null) return false;
        Class<?> type = object instanceof Class<?> c ? c : object instanceof Member m ? m.getDeclaringClass() : object.getClass();
        for (var defining = type.getClassLoader(); defining != null; defining = defining.getParent()) {
            if (defining == loader) return true;
        }
        return false;
    }

    /** For a later pass that must not keep the loader alive. */
    public WeakReference<ClassLoader> weakLoader() {
        return new WeakReference<>(loader);
    }

    @Override
    public String toString() {
        return "CleanTarget[" + id + "]";
    }
}
