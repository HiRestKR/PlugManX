package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.platform.StateTypes;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Decides what may be handed over, copies it, and builds fresh copies on the way back. A class is accepted only by its
 * exact class, as an enum or container of the JDK or the server, or through {@link StateTypes}. Main thread.
 */
public final class StateCodec {
    public static final int MAX_DEPTH = 8;
    public static final int MAX_NODES = 100_000;
    public static final long MAX_BYTES = 8L * 1024 * 1024;
    public static final int MAX_KEYS = 1_024;
    public static final int MAX_KEY_LENGTH = 128;
    static final int NODE_BYTES = 32;

    private static final Set<Class<?>> VALUES = Set.of(String.class, Boolean.class, Byte.class, Short.class,
        Character.class, Integer.class, Long.class, Float.class, Double.class, BigInteger.class, BigDecimal.class,
        UUID.class, Instant.class, Duration.class, LocalDate.class, LocalTime.class, LocalDateTime.class,
        ZonedDateTime.class, OffsetDateTime.class, URI.class, Locale.class);
    private static final Set<Class<?>> ARRAYS = Set.of(boolean[].class, byte[].class, short[].class, char[].class,
        int[].class, long[].class, float[].class, double[].class);
    private static final Set<Class<?>> MAP_KEYS = Set.of(String.class, Integer.class, Long.class, UUID.class);

    /**
     * A copy with what it costs against the limits of the plugin.
     */
    public record Stored(StateValue root, int nodes, long bytes) {
    }

    private final StateTypes types;

    public StateCodec(StateTypes types) {
        this.types = Objects.requireNonNull(types, "types");
    }

    /**
     * @param nodeBudget values that this plugin may still hand over
     * @param byteBudget bytes that this plugin may still hand over
     * @throws StateRejectedException a type is not allowed, or a limit is reached; nothing of the value is kept
     */
    public Stored encode(String key, Object value, int nodeBudget, long byteBudget) {
        var encoder = new StateEncoder(this, types, key, nodeBudget, byteBudget);
        var root = encoder.run(value);
        return new Stored(root, encoder.nodes(), encoder.bytes());
    }

    /**
     * A new object for every call. A server type that the server cannot rebuild throws what the server throws.
     */
    public Object decode(StateValue value) {
        return switch (value) {
            case StateValue.Plain plain -> plain.value();
            case StateValue.Primitives primitives -> copyArray(primitives.array());
            case StateValue.Items items -> {
                var elements = new ArrayList<>(items.elements().size());
                for (var element : items.elements()) elements.add(decode(element));
                yield items.kind() == StateValue.Kind.LIST ? elements : new LinkedHashSet<>(elements);
            }
            case StateValue.Entries entries -> {
                var map = new LinkedHashMap<Object, Object>();
                for (var i = 0; i < entries.keys().size(); i++)
                    map.put(entries.keys().get(i), decode(entries.values().get(i)));
                yield map;
            }
            case StateValue.Server server -> types.decode(server.encoded());
        };
    }

    boolean isValueClass(Class<?> c) {
        return VALUES.contains(c);
    }

    boolean isArrayClass(Class<?> c) {
        return ARRAYS.contains(c);
    }

    boolean isMapKeyClass(Class<?> c) {
        return MAP_KEYS.contains(c);
    }

    /**
     * Loader null is java.base, the platform loader holds the other JDK modules.
     */
    boolean fromJdkOrServer(Class<?> c) {
        var loader = c.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader() || types.isServerClass(c);
    }

    static Object copyArray(Object array) {
        return switch (array) {
            case boolean[] a -> a.clone();
            case byte[] a -> a.clone();
            case short[] a -> a.clone();
            case char[] a -> a.clone();
            case int[] a -> a.clone();
            case long[] a -> a.clone();
            case float[] a -> a.clone();
            case double[] a -> a.clone();
            default -> throw new IllegalArgumentException("not a primitive array");
        };
    }

    static long arrayBytes(Object array) {
        return switch (array) {
            case boolean[] a -> a.length;
            case byte[] a -> a.length;
            case short[] a -> 2L * a.length;
            case char[] a -> 2L * a.length;
            case int[] a -> 4L * a.length;
            case long[] a -> 8L * a.length;
            case float[] a -> 4L * a.length;
            case double[] a -> 8L * a.length;
            default -> throw new IllegalArgumentException("not a primitive array");
        };
    }
}
