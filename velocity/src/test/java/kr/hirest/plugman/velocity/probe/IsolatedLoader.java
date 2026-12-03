package kr.hirest.plugman.velocity.probe;

import java.io.IOException;
import java.util.Set;

/**
 * A class loader that defines the listed classes itself instead of asking its parent, so objects of them are owned by
 * this loader and by no other. Everything else comes from the parent.
 */
public final class IsolatedLoader extends ClassLoader {
    private final Set<String> own;

    public IsolatedLoader(Class<?>... own) {
        super(IsolatedLoader.class.getClassLoader());
        this.own = Set.of(java.util.Arrays.stream(own).map(Class::getName).toArray(String[]::new));
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!own.contains(name)) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            var loaded = findLoadedClass(name);
            if (loaded != null) return loaded;
            try (var in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) throw new ClassNotFoundException(name);
                var bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** A new instance of the class as this loader defines it; the class needs a public no-argument constructor. */
    public Object instance(Class<?> type) {
        try {
            return loadClass(type.getName()).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
