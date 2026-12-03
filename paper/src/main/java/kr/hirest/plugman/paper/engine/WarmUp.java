package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.platform.Tasks;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Makes the first operation after the start of the server as cheap for the main thread as the later ones: the classes of
 * PlugManX are loaded on another thread, and the passes, which only look and find nothing, run once on the main thread,
 * one per tick, so that what they use is linked. No pass runs while an operation does, and everything stops without a
 * word when PlugManX is disabled. A pass that fails is logged for debugging, and the others go on.
 */
public final class WarmUp {
    /**
     * A look at the server that changes nothing.
     *
     * @param work main thread, inside a task of its own
     */
    public record Pass(String name, Runnable work) {
        public Pass {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(work, "work");
        }
    }

    static final Duration DELAY = Duration.ofSeconds(5);
    static final Duration RETRY = Duration.ofSeconds(1);

    private final Tasks tasks;
    private final Consumer<BooleanSupplier> classes;
    private final List<Pass> passes;
    private final BooleanSupplier idle;
    private final Consumer<String> debug;
    private volatile boolean closed;

    /**
     * @param classes loads the classes until what it is given says stop; any thread
     * @param idle    true when no operation runs and none has begun; main thread
     * @param debug   a line for the log when PlugManX debugs
     */
    public WarmUp(Tasks tasks, Consumer<BooleanSupplier> classes, List<Pass> passes, BooleanSupplier idle, Consumer<String> debug) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.classes = Objects.requireNonNull(classes, "classes");
        this.passes = List.copyOf(passes);
        this.idle = Objects.requireNonNull(idle, "idle");
        this.debug = Objects.requireNonNull(debug, "debug");
    }

    /** Once, when the start is over. Any thread. */
    public void start() {
        submit(() -> tasks.async(this::loadClasses));
        submit(() -> tasks.asyncLater(DELAY, () -> queue(0)));
    }

    /** Nothing more is begun. Any thread. */
    public void close() {
        closed = true;
    }

    private void loadClasses() {
        if (closed) return;
        var thread = Thread.currentThread();
        var priority = thread.getPriority();
        thread.setPriority(Thread.MIN_PRIORITY);
        try {
            classes.accept(() -> closed);
        } catch (RuntimeException | LinkageError e) {
            note("classes", e);
        } finally {
            thread.setPriority(priority);
        }
    }

    private void queue(int at) {
        if (!closed && at < passes.size()) submit(() -> tasks.main(() -> run(at)));
    }

    private void run(int at) {
        if (closed) return;
        if (!idle.getAsBoolean()) {
            submit(() -> tasks.asyncLater(RETRY, () -> queue(at)));
            return;
        }
        var pass = passes.get(at);
        try {
            pass.work().run();
        } catch (RuntimeException | LinkageError e) {
            note(pass.name(), e);
        }
        queue(at + 1);
    }

    /** A plugin that is being disabled gets no tasks any more: that is the end. */
    private void submit(Runnable task) {
        if (closed) return;
        try {
            task.run();
        } catch (RuntimeException refused) {
            note("tasks", refused);
            closed = true;
        }
    }

    private void note(String what, Throwable cause) {
        if (!closed) debug.accept("Warm-up: " + what + ": " + cause);
    }
}
