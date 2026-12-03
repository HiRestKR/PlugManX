package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.platform.Encoded;
import kr.hirest.plugman.core.platform.StateTypes;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * One walk over one value. It looks at the class of an object before it touches the object, calls nothing of an object
 * that it rejects, and puts only strings into what it throws. Not thread safe.
 */
final class StateEncoder {
    static final String TOO_MANY_VALUES = "this plugin may hand over at most " + StateCodec.MAX_NODES + " values";
    static final String TOO_MANY_BYTES = "this plugin may hand over at most " + StateCodec.MAX_BYTES / (1024 * 1024) + " MiB";
    private static final String HINT = "store a UUID, a name or plain values instead";
    private static final String KEY_MARK = "<key>";
    private static final int SEGMENT_SHOWN = 32;

    private final StateCodec codec;
    private final StateTypes types;
    private final String key;
    private final int nodeBudget;
    private final long byteBudget;
    private int nodes;
    private long bytes;
    private final IdentityHashMap<Object, Boolean> onPath = new IdentityHashMap<>();
    private final Object[] segmentKey = new Object[StateCodec.MAX_DEPTH + 1];
    private final int[] segmentIndex = new int[StateCodec.MAX_DEPTH + 1];

    StateEncoder(StateCodec codec, StateTypes types, String key, int nodeBudget, long byteBudget) {
        this.codec = codec;
        this.types = types;
        this.key = key;
        this.nodeBudget = nodeBudget;
        this.byteBudget = byteBudget;
    }

    int nodes() {
        return nodes;
    }

    long bytes() {
        return bytes;
    }

    StateValue run(Object value) {
        return visit(value, 1);
    }

    private StateValue visit(Object o, int depth) {
        if (o == null) throw reject("null is not allowed", null, depth);
        var c = o.getClass();
        if (depth > StateCodec.MAX_DEPTH)
            throw reject("nested deeper than " + StateCodec.MAX_DEPTH + " levels", c, depth);
        if (codec.isValueClass(c)) {
            node(c, depth, valueBytes(o));
            return new StateValue.Plain(o);
        }
        if (codec.isArrayClass(c)) {
            node(c, depth, StateCodec.arrayBytes(o));
            return new StateValue.Primitives(StateCodec.copyArray(o));
        }
        if (o instanceof Enum<?> e) {
            checkEnum(e, c, depth);
            node(c, depth, 0);
            return new StateValue.Plain(e);
        }
        if (o instanceof List<?> list) return items(list, StateValue.Kind.LIST, c, depth);
        if (o instanceof Set<?> set) return items(set, StateValue.Kind.SET, c, depth);
        if (o instanceof Map<?, ?> map) return entries(map, c, depth);
        return server(o, c, depth);
    }

    private void checkEnum(Enum<?> e, Class<?> c, int depth) {
        if (!allowed(e.getDeclaringClass(), c, depth))
            throw reject("enums of a plugin are not allowed; " + HINT, c, depth);
    }

    private StateValue items(Collection<?> source, StateValue.Kind kind, Class<?> c, int depth) {
        enter(source, c, depth);
        try {
            node(c, depth, 0);
            var elements = new ArrayList<StateValue>();
            try {
                var index = 0;
                for (var element : source) {
                    segmentKey[depth] = null;
                    segmentIndex[depth] = index++;
                    elements.add(visit(element, depth + 1));
                }
            } catch (StateRejectedException e) {
                throw e;
            } catch (Throwable e) {
                throw reject("could not be read (" + e.getClass().getName() + ")", c, depth);
            }
            return new StateValue.Items(kind, List.copyOf(elements));
        } finally {
            onPath.remove(source);
        }
    }

    private StateValue entries(Map<?, ?> source, Class<?> c, int depth) {
        enter(source, c, depth);
        try {
            node(c, depth, 0);
            var keys = new ArrayList<Object>();
            var values = new ArrayList<StateValue>();
            try {
                for (var entry : source.entrySet()) {
                    segmentKey[depth] = KEY_MARK;
                    keys.add(mapKey(entry.getKey(), depth + 1));
                    segmentKey[depth] = entry.getKey();
                    values.add(visit(entry.getValue(), depth + 1));
                }
            } catch (StateRejectedException e) {
                throw e;
            } catch (Throwable e) {
                throw reject("could not be read (" + e.getClass().getName() + ")", c, depth);
            }
            return new StateValue.Entries(List.copyOf(keys), List.copyOf(values));
        } finally {
            onPath.remove(source);
        }
    }

    private Object mapKey(Object k, int depth) {
        if (k == null) throw reject("null is not allowed as a map key", null, depth);
        var c = k.getClass();
        if (depth > StateCodec.MAX_DEPTH)
            throw reject("nested deeper than " + StateCodec.MAX_DEPTH + " levels", c, depth);
        if (codec.isMapKeyClass(c)) {
            node(c, depth, valueBytes(k));
            return k;
        }
        if (k instanceof Enum<?> e) {
            checkEnum(e, c, depth);
            node(c, depth, 0);
            return e;
        }
        throw reject("map keys must be String, Integer, Long, UUID or an enum", c, depth);
    }

    private StateValue server(Object o, Class<?> c, int depth) {
        Optional<Encoded> encoded;
        try {
            encoded = Objects.requireNonNull(types.encode(o), "encoded");
        } catch (Throwable e) {
            throw reject("the server could not encode it (" + e.getClass().getName() + ")", c, depth);
        }
        if (encoded.isEmpty()) throw reject("is not a type that can be handed over; " + HINT, c, depth);
        node(c, depth, 2L * encoded.get().type().length() + payloadBytes(encoded.get().payload()));
        return new StateValue.Server(encoded.get());
    }

    private boolean allowed(Class<?> type, Class<?> c, int depth) {
        try {
            return codec.fromJdkOrServer(type);
        } catch (Throwable e) {
            throw reject("the server could not say whether it is allowed (" + e.getClass().getName() + ")", c, depth);
        }
    }

    private void enter(Object container, Class<?> c, int depth) {
        if (!allowed(c, c, depth))
            throw reject("is a List, Set or Map class of a plugin; only JDK and server containers are allowed", c, depth);
        if (onPath.put(container, Boolean.TRUE) != null) throw reject("contains itself", c, depth);
    }

    private void node(Class<?> c, int depth, long extraBytes) {
        if (++nodes > nodeBudget)
            throw reject(TOO_MANY_VALUES, c, depth);
        bytes += StateCodec.NODE_BYTES + extraBytes;
        if (bytes > byteBudget)
            throw reject(TOO_MANY_BYTES, c, depth);
    }

    private static long valueBytes(Object o) {
        return switch (o) {
            case String s -> 2L * s.length();
            case BigInteger b -> b.bitLength() / 8 + 1;
            case BigDecimal d -> d.unscaledValue().bitLength() / 8 + 5;
            case URI uri -> 2L * uri.toString().length();
            case Locale locale -> 2L * locale.toString().length();
            default -> 0;
        };
    }

    private static long payloadBytes(Object payload) {
        return switch (payload) {
            case byte[] b -> b.length;
            case String s -> 2L * s.length();
            default -> 64;
        };
    }

    private StateRejectedException reject(String reason, Class<?> offender, int depth) {
        return new StateRejectedException(key, path(depth), offender == null ? null : offender.getName(), reason);
    }

    private String path(int depth) {
        var text = new StringBuilder(StateRejectedException.shorten(key));
        for (var level = 1; level < depth && level < segmentKey.length; level++) {
            if (segmentKey[level] == null) text.append('[').append(segmentIndex[level]).append(']');
            else text.append('{').append(shown(segmentKey[level])).append('}');
        }
        return text.toString();
    }

    private static String shown(Object mapKey) {
        if (mapKey == null) return KEY_MARK;
        var text = mapKey instanceof Enum<?> e ? e.name() : mapKey.toString();
        return text.length() <= SEGMENT_SHOWN ? text : text.substring(0, SEGMENT_SHOWN) + "...";
    }
}
