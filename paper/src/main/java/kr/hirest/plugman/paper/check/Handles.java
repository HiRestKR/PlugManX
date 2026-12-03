package kr.hirest.plugman.paper.check;

import io.papermc.paper.plugin.manager.PaperPluginManagerImpl;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Makes the handles of {@link Internals} and remembers which {@code class#member} each one stands for and whether it is
 * required. A missing required member throws {@link MissingInternalException}; a missing optional one gives
 * {@code null} and is listed in {@link #absent()}. Built once by {@link Internals#resolve()}; no server class is
 * initialised.
 */
final class Handles {
    private static final MethodHandles.Lookup SELF = MethodHandles.lookup();

    private final Map<String, Boolean> asked = new LinkedHashMap<>();
    private final Set<String> absent = new LinkedHashSet<>();

    /** A server class by name, for the few members whose class is not public. Never initialises it. */
    static Class<?> named(String name) {
        try {
            return Class.forName(name, false, PaperPluginManagerImpl.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            throw new MissingInternalException(name, e);
        }
    }

    /** Every key asked for with its required flag. */
    Map<String, Boolean> asked() {
        return Collections.unmodifiableMap(asked);
    }

    /** Optional keys that this server does not have. */
    Set<String> absent() {
        return Collections.unmodifiableSet(absent);
    }

    VarHandle field(Class<?> owner, String name, boolean required) {
        var key = note(owner.getName(), name, required);
        try {
            return MethodHandles.privateLookupIn(owner, SELF).unreflectVarHandle(owner.getDeclaredField(name));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** Same, for an owner that may not exist on this server. */
    VarHandle field(String owner, String name, boolean required) {
        var type = lookup(owner, name, required);
        return type == null ? null : field(type, name, required);
    }

    /** A writer for a field that may be final: the field is made accessible first. */
    MethodHandle setter(String owner, String name, boolean required) {
        var type = lookup(owner, name, required);
        if (type == null) return null;
        var key = note(owner, name, required);
        try {
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return MethodHandles.privateLookupIn(type, SELF).unreflectSetter(field);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    MethodHandle method(Class<?> owner, String name, boolean required, Class<?>... parameters) {
        var key = note(owner.getName(), name, required);
        try {
            return MethodHandles.privateLookupIn(owner, SELF).unreflect(owner.getDeclaredMethod(name, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    MethodHandle method(String owner, String name, boolean required, Class<?>... parameters) {
        var type = lookup(owner, name, required);
        return type == null ? null : method(type, name, required, parameters);
    }

    MethodHandle constructor(Class<?> owner, boolean required, Class<?>... parameters) {
        var key = note(owner.getName(), "<init>", required);
        try {
            return MethodHandles.privateLookupIn(owner, SELF).unreflectConstructor(owner.getDeclaredConstructor(parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** A method that {@code owner} inherits (a protected one of a JDK class, for example), seen from {@code owner} itself. */
    MethodHandle inherited(Class<?> owner, String name, boolean required, Class<?> result, Class<?>... parameters) {
        var key = note(owner.getName(), name, required);
        try {
            return MethodHandles.privateLookupIn(owner, SELF).findVirtual(owner, name, MethodType.methodType(result, parameters));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** The handle itself, or a {@link MissingInternalException} naming the member when this server lacks it. */
    static <T> T need(T handle, String key) {
        if (handle == null) throw new MissingInternalException(key + " (optional, not on this server)");
        return handle;
    }

    /** Passes unchecked exceptions and errors on; anything else cannot come from a handle call. */
    static RuntimeException unwrap(Throwable thrown) {
        if (thrown instanceof Error error) throw error;
        if (thrown instanceof RuntimeException runtime) return runtime;
        return new IllegalStateException(thrown);
    }

    private Class<?> lookup(String owner, String name, boolean required) {
        try {
            return Class.forName(owner, false, PaperPluginManagerImpl.class.getClassLoader());
        } catch (ClassNotFoundException | LinkageError e) {
            return failed(note(owner, name, required), required, e);
        }
    }

    private String note(String owner, String name, boolean required) {
        var key = owner + "#" + name;
        asked.put(key, required);
        return key;
    }

    private <T> T failed(String key, boolean required, Throwable cause) {
        if (required) throw new MissingInternalException(key, cause);
        absent.add(key);
        return null;
    }
}
