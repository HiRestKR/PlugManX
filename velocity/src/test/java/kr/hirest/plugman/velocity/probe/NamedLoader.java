package kr.hirest.plugman.velocity.probe;

import java.io.IOException;
import java.util.Set;

/** A class loader with a name that defines the listed classes itself, so that frames of them carry that loader name. */
final class NamedLoader extends ClassLoader {
    private final Set<String> own;

    NamedLoader(String name, Class<?>... own) {
        super(name, NamedLoader.class.getClassLoader());
        this.own = Set.of(java.util.Arrays.stream(own).map(Class::getName).toArray(String[]::new));
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!own.contains(name)) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            var loaded = findLoadedClass(name);
            if (loaded != null) return loaded;
            try (var in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                var bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    Object instance(Class<?> type) {
        try {
            return loadClass(type.getName()).getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
