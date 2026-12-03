package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * When the running instance of a plugin was loaded: the time of the load for what PlugManX loaded itself, otherwise one
 * fixed moment. That moment is when PlugManX's own {@code onLoad} ran, if it came with the server start (every jar is
 * open by then), and the start of the JVM if PlugManX itself was loaded later. Any thread.
 */
public final class LoadTimes {
    private final Clock clock;
    private final Instant start;
    private final Map<PluginId, Instant> loads = new ConcurrentHashMap<>();

    public LoadTimes(Clock clock, Instant start) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.start = Objects.requireNonNull(start, "start");
    }

    public Instant loadedAt(PluginId id) {
        return loads.getOrDefault(id, start);
    }

    void loaded(PluginId id) {
        loads.put(id, clock.instant());
    }

    void gone(PluginId id) {
        loads.remove(id);
    }
}
