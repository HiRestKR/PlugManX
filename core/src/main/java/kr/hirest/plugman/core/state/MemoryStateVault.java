package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The vault that lives in memory only, one operation at a time. It holds copies of JDK and server values and strings,
 * so the old class loader of a plugin cannot be reached through it. Methods take one lock, under which no plugin or
 * server code runs; core calls them on main.
 */
public final class MemoryStateVault implements StateVault {
    private final StateCodec codec;
    private final Consumer<Reason> sink;
    private final Object lock = new Object();
    private final Map<PluginId, StateSlot> slots = new LinkedHashMap<>();
    private final Set<PluginId> rolledBack = new HashSet<>();
    private String openId;
    private boolean sealed;

    /**
     * @param sink gets a {@code state.rejected} reason for every put that is refused, also when the plugin catches it
     */
    public MemoryStateVault(StateCodec codec, Consumer<Reason> sink) {
        this.codec = Objects.requireNonNull(codec, "codec");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    @Override
    public void open(String opId, Map<PluginId, String> members) {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(members, "members");
        synchronized (lock) {
            if (openId != null) throw new IllegalStateException("Operation " + openId + " still holds state");
            openId = opId;
            sealed = false;
            members.forEach((id, version) -> slots.put(id, new StateSlot(id, version, codec, sink)));
        }
    }

    @Override
    public Writer writer(PluginId id) {
        synchronized (lock) {
            if (openId == null || sealed) throw new IllegalStateException("No operation is collecting state");
            var slot = slots.get(id);
            if (slot == null) throw new IllegalArgumentException(id.name() + " is not being reloaded by operation " + openId);
            return slot.writer();
        }
    }

    @Override
    public void seal() {
        synchronized (lock) {
            if (openId == null) return;
            sealed = true;
            slots.values().forEach(StateSlot::seal);
        }
    }

    @Override
    public Optional<Reader> reader(PluginId id) {
        synchronized (lock) {
            var slot = openId != null && sealed ? slots.get(id) : null;
            if (slot == null || !slot.hasValues()) return Optional.empty();
            return Optional.of(slot.reader(rolledBack.contains(id)));
        }
    }

    @Override
    public void rolledBack(PluginId id) {
        synchronized (lock) {
            var slot = openId != null ? slots.get(id) : null;
            if (slot == null) return;
            rolledBack.add(id);
            slot.forgetReads();
        }
    }

    @Override
    public void drop(PluginId id) {
        synchronized (lock) {
            var slot = openId != null && !sealed ? slots.get(id) : null;
            if (slot != null) slot.drop();
        }
    }

    @Override
    public List<Reason> close(String opId) {
        synchronized (lock) {
            if (openId == null || !openId.equals(opId)) return List.of();
            return clear();
        }
    }

    @Override
    public void discard() {
        synchronized (lock) {
            clear();
        }
    }

    private List<Reason> clear() {
        var unread = new ArrayList<Reason>();
        for (var slot : slots.values()) {
            slot.unread().ifPresent(unread::add);
            slot.close();
        }
        slots.clear();
        rolledBack.clear();
        openId = null;
        sealed = false;
        return unread;
    }
}
