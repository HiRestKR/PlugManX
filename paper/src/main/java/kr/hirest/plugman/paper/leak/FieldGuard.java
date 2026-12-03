package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.paper.link.LoadedClasses;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides whether the fields of a class may be listed. {@code Class.getDeclaredFields} resolves the type of every field
 * through the loader that defined the class, which runs that loader's code and, for a type of another plugin, records the
 * other plugin's class in this loader for good: the walk would link plugins that were never linked, and the other
 * plugin's loader could then not be collected. So the fields of a class of the server or the JDK are listed freely, and
 * the fields of any other class only when the class file says that every field type is already resolved by its loader
 * ({@link LoadedClasses}) or is a class of the server or the JDK. The class file is read from the jar of that loader
 * alone ({@code findResource}, which does not ask parents); a class without readable bytes (a hidden class, a closed
 * loader, a loader that is not a {@code URLClassLoader}) is not listed. Nothing here loads a class of a plugin.
 *
 * <p>Other reflection of the walk stays away from this effect: it reads fields only through the {@code Field} objects
 * that this guard let be made, asks {@code getSuperclass}, {@code getComponentType}, {@code isAssignableFrom} and the
 * module, which concern classes that are already resolved, and never lists methods, constructors, annotations, record
 * components or nested classes. Local to one walk, as it caches by name.
 */
final class FieldGuard {
    private final LoadedClasses loaded;
    private final ClassLoader server;
    private final Map<String, Boolean> serverNames = new HashMap<>();

    FieldGuard(LoadedClasses loaded, ClassLoader server) {
        this.loaded = loaded;
        this.server = server;
    }

    FieldGuard(LoadedClasses loaded) {
        this(loaded, Trust.serverLoader());
    }

    /** Finds nothing resolved: only classes of the server and the JDK can be listed. */
    static final LoadedClasses NOTHING = new LoadedClasses() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public Class<?> find(ClassLoader loader, String name) {
                return null;
            }

            @Override
            public ClassLoader libraries(ClassLoader pluginLoader) {
                return null;
            }
    };

    static FieldGuard strict() {
        return new FieldGuard(NOTHING);
    }

    /** True when {@code getDeclaredFields} on the class is safe. */
    boolean readable(Class<?> type) {
        var loader = type.getClassLoader();
        if (Trust.server(loader)) return true;
        if (!(loader instanceof URLClassLoader urls) || type.isHidden()) return false;
        var names = fieldTypes(urls, type);
        if (names == null) return false;
        for (var name : names) {
            if (!resolved(loader, name)) return false;
        }
        return true;
    }

    private boolean resolved(ClassLoader loader, String name) {
        return loaded.find(loader, name) != null || serverKnows(name);
    }

    private boolean serverKnows(String name) {
        var known = serverNames.get(name);
        if (known == null) {
            try {
                Class.forName(name, false, server);
                known = true;
            } catch (ClassNotFoundException | LinkageError absent) {
                known = false;
            }
            serverNames.put(name, known);
        }
        return known;
    }

    /** The binary names of the reference types of the fields, or null when the class file cannot be read. */
    private static List<String> fieldTypes(URLClassLoader loader, Class<?> type) {
        var url = loader.findResource(type.getName().replace('.', '/') + ".class");
        if (url == null) return null;
        try {
            var connection = url.openConnection();
            connection.setUseCaches(false);
            byte[] bytes;
            try (var in = connection.getInputStream()) {
                bytes = in.readAllBytes();
            }
            var names = new ArrayList<String>();
            for (var field : ClassFile.of().parse(bytes).fields()) {
                var kind = field.fieldTypeSymbol();
                while (kind.isArray()) kind = kind.componentType();
                if (kind.isPrimitive()) continue;
                var descriptor = kind.descriptorString();
                names.add(descriptor.substring(1, descriptor.length() - 1).replace('/', '.'));
            }
            return names;
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }
}
