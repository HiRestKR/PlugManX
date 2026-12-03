package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.Tasks;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * The lines of {@code paperReloadDebug}: one per part of a step, with PlugManX's own time in it, which is what is left
 * after the parts inside it and the code of the plugin. The lines are kept until the operation is over, because writing
 * to the console costs more than most parts. While it is off a part costs one look at the config. Main thread, except
 * {@link #async}.
 */
public final class StepTrace {
    /** Never on. */
    static final StepTrace OFF = new StepTrace(() -> false, System::nanoTime, line -> {
    });

    private static final Scope NOTHING = () -> {
    };

    private final class Frame implements Scope {
        /** Null for what only takes time away from the part around it. */
        private final String step;
        private final PluginId id;
        private final long start = nanos.getAsLong();
        private long inner;
        private boolean closed;

        private Frame(String step, PluginId id) {
            this.step = step;
            this.id = id;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            var elapsed = nanos.getAsLong() - start;
            open.remove(this);
            var around = open.peek();
            if (around != null) around.inner += elapsed;
            if (step != null) lines.add(line(step, id, elapsed - inner));
        }
    }

    private final BooleanSupplier on;
    private final LongSupplier nanos;
    private final Consumer<Reason> out;
    private final Deque<Frame> open = new ArrayDeque<>();
    private final List<Reason> lines = new ArrayList<>();

    /**
     * @param on  whether the config asks for it; any thread
     * @param out prints a line on the console; any thread
     */
    public StepTrace(BooleanSupplier on, LongSupplier nanos, Consumer<Reason> out) {
        this.on = Objects.requireNonNull(on, "on");
        this.nanos = Objects.requireNonNull(nanos, "nanos");
        this.out = Objects.requireNonNull(out, "out");
    }

    /**
     * @param part what of the step, or empty for all of it
     */
    Scope enter(Step step, String part, PluginId id) {
        return on.getAsBoolean() ? push(part.isEmpty() ? step.name() : step + "/" + part, id) : NOTHING;
    }

    /** A recorder that also tells this what is not PlugManX's own time. */
    StepRecorder watch(StepRecorder recorder) {
        return on.getAsBoolean() ? new Watched(recorder) : recorder;
    }

    /** A part that runs somewhere else, or ends in another tick: its whole time, said at once. Any thread. */
    void async(Step step, PluginId id, long spent) {
        if (on.getAsBoolean()) out.accept(line(step.name(), id, spent));
    }

    /** Any thread. */
    long now() {
        return nanos.getAsLong();
    }

    /** Prints what has come together, in the next tick; now, when there is none any more. */
    void flush(Tasks tasks) {
        if (lines.isEmpty()) return;
        var held = List.copyOf(lines);
        lines.clear();
        try {
            tasks.main(() -> held.forEach(out));
        } catch (RuntimeException closing) {
            held.forEach(out);
        }
    }

    private Scope push(String step, PluginId id) {
        var frame = new Frame(step, id);
        open.push(frame);
        return frame;
    }

    private static Reason line(String step, PluginId id, long nanos) {
        return Reason.of(MessageKey.DEBUG_STEP, step, id.equals(PluginId.OPERATION) ? "" : id.name(), String.format(Locale.ROOT, "%.3f", nanos / 1e6));
    }

    private final class Watched implements StepRecorder {
        private final StepRecorder recorder;

        private Watched(StepRecorder recorder) {
            this.recorder = recorder;
        }

        private Scope away(Scope scope) {
            var frame = push(null, null);
            return () -> {
                frame.close();
                scope.close();
            };
        }

        @Override
        public Scope enter(Step s, PluginId id) {
            return recorder.enter(s, id);
        }

        @Override
        public Scope pluginCode(Step s, PluginId id) {
            return away(recorder.pluginCode(s, id));
        }

        @Override
        public Scope waiting(Step s, PluginId id) {
            return away(recorder.waiting(s, id));
        }

        @Override
        public void async(Step s, PluginId id, long nanos) {
            recorder.async(s, id, nanos);
        }

        @Override
        public void clean(String what, int n) {
            recorder.clean(what, n);
        }
    }
}
