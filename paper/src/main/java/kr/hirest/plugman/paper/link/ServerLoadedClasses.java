package kr.hirest.plugman.paper.link;

import io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader;
import kr.hirest.plugman.paper.check.ClassLoaderInternals;
import org.bukkit.plugin.java.PluginClassLoader;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * {@link LoadedClasses} for the loaders of a running server. {@code findLoadedClass} is protected in {@code ClassLoader}, but
 * a lookup on the class of the loader itself ({@code privateLookupIn(loader.getClass(), lookup())}) may call it on that
 * loader, as the loader's class is a subclass: so it works for the server's plugin loaders and for any other loader class
 * that lives in an unnamed module, such as the loader of an addon or expansion. A loader whose class is in a closed module
 * (a plain {@code java.net.URLClassLoader}) cannot be asked and answers null: that is a blind spot, not an error.
 *
 * <p>The handle is looked up once per loader class and kept in a {@link ClassValue}, that is, in the loader's class itself,
 * as a weak association: this object holds no handle, class or loader, so it keeps no plugin loader alive, and the handle
 * of a class goes away with that class. Any thread.
 */
public final class ServerLoadedClasses implements LoadedClasses {
    private static final MethodType FIND = MethodType.methodType(Class.class, String.class);

    private final ClassLoaderInternals internals;
    private final Supplier<? extends Collection<? extends ClassLoader>> sample;
    private final List<Class<?>> kinds;
    private final ClassValue<Optional<MethodHandle>> handles = new ClassValue<>() {
        @Override
        protected Optional<MethodHandle> computeValue(Class<?> type) {
            try {
                return Optional.of(MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVirtual(type, "findLoadedClass", FIND));
            } catch (ReflectiveOperationException | RuntimeException e) {
                return Optional.empty();
            }
        }
    };

    /**
     * @param sample the loaded plugin loaders, to find out whether this server lets them be asked; both kinds count when
     *               both are loaded
     */
    public ServerLoadedClasses(ClassLoaderInternals internals, Supplier<? extends Collection<? extends ClassLoader>> sample) {
        this(internals, sample, List.of(PluginClassLoader.class, PaperPluginClassLoader.class));
    }

    ServerLoadedClasses(ClassLoaderInternals internals, Supplier<? extends Collection<? extends ClassLoader>> sample, List<Class<?>> kinds) {
        this.internals = internals;
        this.sample = sample;
        this.kinds = kinds;
    }

    /**
     * True when at least one plugin loader is loaded and every class of plugin loader that is loaded can be asked: a kind
     * that cannot would make {@link #find} answer nothing for it, and the plan would not know.
     */
    @Override
    public boolean available() {
        var asked = new HashSet<Class<?>>();
        var any = false;
        for (var loader : sample.get()) {
            if (kinds.stream().noneMatch(kind -> kind.isInstance(loader))) continue;
            any = true;
            if (asked.add(loader.getClass()) && handles.get(loader.getClass()).isEmpty()) return false;
        }
        return any;
    }

    @Override
    public Class<?> find(ClassLoader loader, String name) {
        var handle = handles.get(loader.getClass()).orElse(null);
        if (handle == null) return null;
        try {
            return (Class<?>) handle.invoke(loader, name);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException("findLoadedClass failed for " + loader.getClass().getName(), e);
        }
    }

    @Override
    public ClassLoader libraries(ClassLoader pluginLoader) {
        if (pluginLoader instanceof PluginClassLoader spigot) return internals.spigotLibraries(spigot);
        if (pluginLoader instanceof PaperPluginClassLoader paper) return internals.paperLibraries(paper);
        return null;
    }
}
