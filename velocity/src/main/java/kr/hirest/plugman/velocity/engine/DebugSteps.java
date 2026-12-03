package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Prints every step and every cleaner with its time when the config says so ({@code velocityReloadDebug}): {@code CLEAN},
 * {@code CLEAN/commands}, {@code DISABLE/plugin} for code of the plugin, {@code DISABLE/wait} for what is only waited for. A
 * step's time includes what is inside it. When it is off the recorder of core is used as it is and nothing is measured.
 * Engine thread, {@link #async} on any.
 */
final class DebugSteps {
    private final BooleanSupplier on;
    private final Function<Reason, String> text;
    private final Consumer<String> lines;

    DebugSteps(BooleanSupplier on, Function<Reason, String> text, Consumer<String> lines) {
        this.on = Objects.requireNonNull(on, "on");
        this.text = Objects.requireNonNull(text, "text");
        this.lines = Objects.requireNonNull(lines, "lines");
    }

    /** The recorder for one call of the engine: the given one, or one that prints as well. */
    StepRecorder around(StepRecorder rec) {
        return on.getAsBoolean() ? new Printing(rec) : rec;
    }

    /** Runs one cleaner of a step. */
    static void part(StepRecorder rec, Step step, PluginId id, String name, Runnable cleaner) {
        if (!(rec instanceof Printing printing)) {
            cleaner.run();
            return;
        }
        var start = System.nanoTime();
        try {
            cleaner.run();
        } finally {
            printing.print(step + "/" + name, id, start);
        }
    }

    /** What ran on another thread. */
    void async(Step step, PluginId id, long start) {
        if (on.getAsBoolean()) print(step.name(), id, start);
    }

    private void print(String step, PluginId id, long start) {
        lines.accept(text.apply(Reason.of(MessageKey.DEBUG_STEP, step, id.name(), String.format(Locale.ROOT, "%.1f", (System.nanoTime() - start) / 1e6))));
    }

    private final class Printing implements StepRecorder {
        private final StepRecorder rec;

        private Printing(StepRecorder rec) {
            this.rec = rec;
        }

        private void print(String step, PluginId id, long start) {
            DebugSteps.this.print(step, id, start);
        }

        private Scope printed(Scope scope, String step, PluginId id) {
            var start = System.nanoTime();
            return () -> {
                scope.close();
                print(step, id, start);
            };
        }

        @Override
        public Scope enter(Step s, PluginId id) {
            return printed(rec.enter(s, id), s.name(), id);
        }

        @Override
        public Scope pluginCode(Step s, PluginId id) {
            return printed(rec.pluginCode(s, id), s + "/plugin", id);
        }

        @Override
        public Scope waiting(Step s, PluginId id) {
            return printed(rec.waiting(s, id), s + "/wait", id);
        }

        @Override
        public void async(Step s, PluginId id, long nanos) {
            rec.async(s, id, nanos);
        }

        @Override
        public void clean(String what, int n) {
            rec.clean(what, n);
        }
    }
}
