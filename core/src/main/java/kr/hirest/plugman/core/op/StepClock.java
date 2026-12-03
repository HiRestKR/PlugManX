package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Times the steps of one bundle. A scope's own main time is what is left after the scopes inside it, so no time counts
 * twice, and neither the code of the plugin ({@code pluginCode} scopes) nor what is only waited for ({@code waiting} scopes)
 * is part of PlugManX's own time. Scopes belong to the
 * main thread; {@code async}, {@code clean} and the readers may be called from any thread.
 */
final class StepClock implements StepRecorder {
    private record Key(Step step, PluginId id, boolean code) {
    }

    private static final class Total {
        long main;
        long async;
        long wait;
    }

    private final class Frame implements Scope {
        private final Key key;
        private final boolean waits;
        private final long start = nanos.getAsLong();
        private long inner;
        private boolean closed;

        Frame(Key key, boolean waits) {
            this.key = key;
            this.waits = waits;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            var elapsed = nanos.getAsLong() - start;
            open.remove(this);
            if (waits) add(key, 0, 0, elapsed - inner);
            else add(key, elapsed - inner, 0, 0);
            var parent = open.peek();
            if (parent != null) parent.inner += elapsed;
        }
    }

    private final LongSupplier nanos;
    private final Deque<Frame> open = new ArrayDeque<>();
    private final Map<Key, Total> totals = new LinkedHashMap<>();
    private final Map<String, Integer> cleaned = new LinkedHashMap<>();

    StepClock(LongSupplier nanos) {
        this.nanos = nanos;
    }

    @Override
    public Scope enter(Step s, PluginId id) {
        return push(new Key(s, id, false), false);
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        return push(new Key(s, id, true), false);
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        return push(new Key(s, id, false), true);
    }

    @Override
    public void async(Step s, PluginId id, long nanos) {
        add(new Key(s, id, false), 0, nanos, 0);
    }

    @Override
    public synchronized void clean(String what, int n) {
        cleaned.merge(what, n, Integer::sum);
    }

    /**
     * Time spent waiting, for example for a plugin to become quiet.
     */
    void waited(Step s, PluginId id, long nanos) {
        add(new Key(s, id, false), 0, 0, nanos);
    }

    synchronized List<StepTiming> timings() {
        var all = new ArrayList<StepTiming>();
        totals.forEach((key, t) -> all.add(new StepTiming(key.step(), key.id(), t.main, t.async, t.wait, 0, 0, key.code())));
        return all;
    }

    /**
     * Main-thread time of PlugManX itself: everything but the code of plugins.
     */
    synchronized long ownMainNanos() {
        return totals.entrySet().stream().filter(e -> !e.getKey().code()).mapToLong(e -> e.getValue().main).sum();
    }

    synchronized List<CleanCount> cleaned() {
        var all = new ArrayList<CleanCount>();
        cleaned.forEach((what, count) -> all.add(new CleanCount(what, count)));
        return all;
    }

    private Frame push(Key key, boolean waits) {
        var frame = new Frame(key, waits);
        open.push(frame);
        return frame;
    }

    private synchronized void add(Key key, long main, long async, long wait) {
        var total = totals.computeIfAbsent(key, k -> new Total());
        total.main += main;
        total.async += async;
        total.wait += wait;
    }
}
