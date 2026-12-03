package kr.hirest.plugman.velocity.internals;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Makes the handles of the {@code *Handles} classes from class names, because no proxy class is linked at compile time,
 * and remembers which {@code class#member} each one stands for and whether it is required. A missing required member
 * throws {@link MissingInternalException}; a missing optional one gives {@code null} and is listed in {@link #absent()}.
 * No proxy class is initialised. Built once by {@link VelocityInternals#resolve}.
 */
final class Handles {
    /** Package prefix of the proxy classes. */
    static final String P = "com.velocitypowered.proxy.";

    private static final MethodHandles.Lookup SELF = MethodHandles.lookup();

    private final ClassLoader proxy;
    private final Map<String, Boolean> asked = new LinkedHashMap<>();
    private final Set<String> absent = new LinkedHashSet<>();

    Handles(ClassLoader proxy) {
        this.proxy = Objects.requireNonNull(proxy, "proxy");
    }

    /** A proxy class by name; never initialises it. */
    Class<?> type(String name) {
        try {
            return Class.forName(name, false, proxy);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new MissingInternalException(name, e);
        }
    }

    /** Every key asked for with its required flag. */
    Map<String, Boolean> asked() {
        return Collections.unmodifiableMap(asked);
    }

    /** Optional keys that this proxy does not have. */
    Set<String> absent() {
        return Collections.unmodifiableSet(absent);
    }

    /** Instance or static field, for reading and writing with the access modes of a {@link VarHandle}. */
    VarHandle field(String owner, String name, boolean required) {
        var key = note(owner + "#" + name, required);
        try {
            var type = Class.forName(owner, false, proxy);
            return MethodHandles.privateLookupIn(type, SELF).unreflectVarHandle(type.getDeclaredField(name));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** A writer for an instance field that may be final: the field is made accessible first. Type {@code (Owner,Type)void}. */
    MethodHandle setter(String owner, String name, boolean required) {
        var key = note(owner + "#" + name + "=", required);
        try {
            var type = Class.forName(owner, false, proxy);
            var field = type.getDeclaredField(name);
            field.setAccessible(true);
            return MethodHandles.privateLookupIn(type, SELF).unreflectSetter(field);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** Reader for a static field; the class is initialised when the handle is first called. */
    MethodHandle staticGetter(String owner, String name, boolean required) {
        var key = note(owner + "#" + name, required);
        try {
            var type = Class.forName(owner, false, proxy);
            return MethodHandles.privateLookupIn(type, SELF).unreflectGetter(type.getDeclaredField(name));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /**
     * The method of {@code owner} or of a superclass whose parameters have these simple names (overloads are told apart
     * that way). Protected and private methods work because the lookup is private to {@code owner}.
     */
    MethodHandle method(String owner, String name, boolean required, String... params) {
        var key = note(owner + "#" + name, required);
        try {
            var type = Class.forName(owner, false, proxy);
            var wanted = "(" + String.join(",", params) + ")";
            for (var c = type; c != null; c = c.getSuperclass()) {
                for (var m : c.getDeclaredMethods()) {
                    if (!m.getName().equals(name) || !Member.paramText(m.getParameterTypes()).equals(wanted)) continue;
                    var lookup = MethodHandles.privateLookupIn(type, SELF);
                    var shape = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                    return Modifier.isStatic(m.getModifiers()) ? lookup.findStatic(type, name, shape) : lookup.findVirtual(type, name, shape);
                }
            }
            throw new NoSuchMethodException(owner + "#" + name + wanted);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    MethodHandle constructor(String owner, boolean required, String... params) {
        var key = note(owner + "#" + Member.INIT, required);
        try {
            var type = Class.forName(owner, false, proxy);
            var wanted = "(" + String.join(",", params) + ")";
            for (var c : type.getDeclaredConstructors()) {
                if (Member.paramText(c.getParameterTypes()).equals(wanted)) {
                    return MethodHandles.privateLookupIn(type, SELF).unreflectConstructor(c);
                }
            }
            throw new NoSuchMethodException(owner + wanted);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return failed(key, required, e);
        }
    }

    /** The handle itself, or a {@link MissingInternalException} naming the member when this proxy lacks it. */
    static <T> T need(T handle, String key) {
        if (handle == null) throw new MissingInternalException(key + " (optional, not on this proxy)");
        return handle;
    }

    /** Calls a handle with boxed arguments; errors and unchecked exceptions pass through, a checked one is wrapped. */
    static Object call(MethodHandle handle, Object... arguments) {
        try {
            return handle.invokeWithArguments(arguments);
        } catch (Throwable thrown) {
            throw unwrap(thrown);
        }
    }

    /** Passes unchecked exceptions and errors on; anything else cannot come from a handle call. */
    static RuntimeException unwrap(Throwable thrown) {
        if (thrown instanceof Error error) throw error;
        if (thrown instanceof RuntimeException runtime) return runtime;
        return new IllegalStateException(thrown);
    }

    /** {@code arguments} copied into a new array of the proxy type {@code element}. */
    static Object array(Class<?> element, Object... values) {
        var array = java.lang.reflect.Array.newInstance(element, values.length);
        for (var i = 0; i < values.length; i++) java.lang.reflect.Array.set(array, i, values[i]);
        return array;
    }

    private String note(String key, boolean required) {
        asked.put(key, required);
        return key;
    }

    private <T> T failed(String key, boolean required, Throwable cause) {
        if (required) throw new MissingInternalException(key, cause);
        absent.add(key);
        return null;
    }
}
