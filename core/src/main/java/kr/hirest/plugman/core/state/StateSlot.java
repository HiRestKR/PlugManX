package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.util.Copies;

import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * What one plugin saved during one operation, with the limits that apply to this plugin alone. The totals change
 * only under the lock of the slot, so a plugin that keeps its handle and uses it from another thread cannot break them. No
 * plugin or server code runs under that lock.
 */
final class StateSlot {
    private final PluginId id;
    private final String fromVersion;
    private final StateCodec codec;
    private final Consumer<Reason> sink;
    private final Map<String, StateCodec.Stored> values = new LinkedHashMap<>();
    private final Set<String> used = new HashSet<>();
    private final Map<String, String> undecodable = new LinkedHashMap<>();
    private int nodes;
    private long bytes;
    private boolean sealed;
    private boolean closed;
    private final StateVault.Writer writer = this::put;

    StateSlot(PluginId id, String fromVersion, StateCodec codec, Consumer<Reason> sink) {
        this.id = id;
        this.fromVersion = fromVersion;
        this.codec = codec;
        this.sink = sink;
    }

    StateVault.Writer writer() {
        return writer;
    }

    synchronized StateVault.Reader reader(boolean afterRollback) {
        return new SlotReader(afterRollback);
    }

    synchronized boolean hasValues() {
        return !closed && !values.isEmpty();
    }

    synchronized void seal() {
        sealed = true;
    }

    synchronized void drop() {
        values.clear();
        nodes = 0;
        bytes = 0;
    }

    /**
     * Another instance gets the values: what the one before it read does not count.
     */
    synchronized void forgetReads() {
        used.clear();
        undecodable.clear();
    }

    /**
     * Keys that the new instance did not read, or that the server could not rebuild.
     */
    synchronized Optional<Reason> unread() {
        if (closed || !sealed) return Optional.empty();
        var keys = new ArrayList<String>();
        for (var key : values.keySet()) {
            if (used.contains(key)) continue;
            var failure = undecodable.get(key);
            keys.add(failure == null ? key : key + " (" + failure + ")");
        }
        if (keys.isEmpty()) return Optional.empty();
        return Optional.of(new Reason(MessageKey.STATE_UNREAD, List.of(id.name(), String.join(", ", keys))));
    }

    synchronized void close() {
        closed = true;
        values.clear();
        used.clear();
        undecodable.clear();
        nodes = 0;
        bytes = 0;
    }

    /**
     * The value is read without the lock: that runs code of the plugin, which may put again or wait for another thread.
     * So the limits are checked twice, first as a bound for the walk, then against the totals of that moment.
     */
    private void put(String key, Object value) {
        try {
            commit(key, value, encode(key, value));
        } catch (StateRejectedException e) {
            sink.accept(new Reason(MessageKey.STATE_REJECTED, List.of(id.name(), e.key(), String.valueOf(e.typeName()))));
            throw e;
        }
    }

    private StateCodec.Stored encode(String key, Object value) {
        int nodeBudget;
        long byteBudget;
        synchronized (this) {
            checkOpen();
            checkKey(key);
            checkCount(key, value);
            nodeBudget = nodeBudget(key);
            byteBudget = byteBudget(key);
        }
        return codec.encode(key, value, nodeBudget, byteBudget);
    }

    private synchronized void commit(String key, Object value, StateCodec.Stored stored) {
        checkOpen();
        checkCount(key, value);
        if (stored.nodes() > nodeBudget(key)) throw rejected(key, value, StateEncoder.TOO_MANY_VALUES);
        if (stored.bytes() > byteBudget(key)) throw rejected(key, value, StateEncoder.TOO_MANY_BYTES);
        var old = values.put(key, stored);
        used.remove(key);
        nodes += stored.nodes() - (old == null ? 0 : old.nodes());
        bytes += stored.bytes() + (old == null ? keyBytes(key) : -old.bytes());
    }

    private int nodeBudget(String key) {
        var old = values.get(key);
        return StateCodec.MAX_NODES - nodes + (old == null ? 0 : old.nodes());
    }

    private long byteBudget(String key) {
        var old = values.get(key);
        return StateCodec.MAX_BYTES - bytes + (old == null ? -keyBytes(key) : old.bytes());
    }

    private static long keyBytes(String key) {
        return 2L * key.length();
    }

    private void checkOpen() {
        if (closed || sealed) throw new IllegalStateException("The state of " + id.name() + " can no longer be changed");
    }

    private void checkCount(String key, Object value) {
        if (!values.containsKey(key) && values.size() >= StateCodec.MAX_KEYS)
            throw rejected(key, value, "this plugin may hand over at most " + StateCodec.MAX_KEYS + " keys");
    }

    private static StateRejectedException rejected(String key, Object value, String reason) {
        return new StateRejectedException(key, StateRejectedException.shorten(key), typeOf(value), reason);
    }

    private static void checkKey(String key) {
        if (key == null) throw new StateRejectedException(null, null, null, "the key is null");
        if (key.isEmpty()) throw new StateRejectedException(key, key, "java.lang.String", "the key is empty");
        if (key.length() > StateCodec.MAX_KEY_LENGTH)
            throw new StateRejectedException(key, StateRejectedException.shorten(key), "java.lang.String", "the key is longer than "
                + StateCodec.MAX_KEY_LENGTH + " characters");
    }

    private static String typeOf(Object value) {
        return value == null ? null : value.getClass().getName();
    }

    private synchronized Set<String> keys() {
        return closed ? Set.of() : Copies.set(values.keySet(), "keys");
    }

    /**
     * The rebuilding runs server code, so it is done without the lock. A key counts as read only when the value had the
     * wanted type.
     */
    private Optional<Object> read(String key, Class<?> wanted) {
        StateCodec.Stored stored;
        synchronized (this) {
            stored = closed || key == null ? null : values.get(key);
        }
        if (stored == null) return Optional.empty();
        try {
            var value = Optional.of(codec.decode(stored.root())).filter(wanted::isInstance);
            synchronized (this) {
                if (value.isPresent() && !closed) used.add(key);
            }
            return value;
        } catch (Throwable e) {
            synchronized (this) {
                if (!closed) undecodable.put(key, e.getClass().getName());
            }
            return Optional.empty();
        }
    }

    private final class SlotReader implements StateVault.Reader {
        private final boolean afterRollback;

        private SlotReader(boolean afterRollback) {
            this.afterRollback = afterRollback;
        }

        @Override
        public String fromVersion() {
            return fromVersion;
        }

        @Override
        public boolean afterRollback() {
            return afterRollback;
        }

        @Override
        public Set<String> keys() {
            return StateSlot.this.keys();
        }

        @Override
        public Optional<Object> get(String key) {
            return read(key, Object.class);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Optional<T> get(String key, Class<T> type) {
            var wanted = MethodType.methodType(type).wrap().returnType();
            return read(key, wanted).map(value -> (T) value);
        }
    }
}
