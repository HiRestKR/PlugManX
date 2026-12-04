package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.paper.command.CommandPrewarm;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Has the code of the main slice of an operation compiled when the slice begins, without the main thread's time: the
 * JVM drops compiled code that has not run for a while, and a reload is rare, so the first one after a quiet hour runs
 * interpreted. Before an operation is queued for the main thread, on the thread that prepares it, the command code runs
 * on private objects for a few hundred milliseconds ({@link CommandPrewarm}), then waits a moment for the compiler. It
 * is skipped when it or an operation finished a minute ago, because the code is still there; one runs at a time, and a
 * second operation that asks meanwhile waits for it. A failure is noted for debugging and changes nothing. Never on the
 * main thread; touches no object of the server.
 */
public final class ReloadWarm {
    /** What is run: the rounds it may take, the time it may take and the question whether to stop. Returns the rounds done. */
    @FunctionalInterface
    interface Rounds {
        int run(int rounds, long budgetNanos, BooleanSupplier stop);
    }

    /** Waits for the compiler. */
    @FunctionalInterface
    interface Pause {
        void millis(long millis) throws InterruptedException;
    }

    static final int ROUNDS = 20;
    static final long BUDGET_NANOS = 400_000_000L;
    static final long PAUSE_MILLIS = 30;
    static final long FRESH_NANOS = 60_000_000_000L;
    private static final long NEVER = Long.MIN_VALUE;

    private final Rounds rounds;
    private final LongSupplier nanos;
    private final Pause pause;
    private final Consumer<String> debug;
    private final Object one = new Object();
    private volatile long last = NEVER;
    private volatile boolean closed;

    ReloadWarm(Rounds rounds, LongSupplier nanos, Pause pause, Consumer<String> debug) {
        this.rounds = Objects.requireNonNull(rounds, "rounds");
        this.nanos = Objects.requireNonNull(nanos, "nanos");
        this.pause = Objects.requireNonNull(pause, "pause");
        this.debug = Objects.requireNonNull(debug, "debug");
    }

    /** The commands of a reload, on a tree of our own. */
    public static ReloadWarm live(Consumer<String> debug) {
        var commands = new CommandPrewarm();
        return new ReloadWarm((count, budget, stop) -> commands.run(EmptyTarget.make().meta(), count, budget, stop), System::nanoTime,
            Thread::sleep, debug);
    }

    /** Does nothing, ever. */
    static ReloadWarm off() {
        return new ReloadWarm((count, budget, stop) -> 0, () -> 0L, millis -> {
        }, line -> {
        });
    }

    /** Off the main thread, before the operation is queued. Returns when the code is ready, or at once when it is. */
    public void beforeMain() {
        synchronized (one) {
            if (closed || fresh()) return;
            var thread = Thread.currentThread();
            var priority = thread.getPriority();
            thread.setPriority(Thread.MIN_PRIORITY);
            try {
                var done = rounds.run(ROUNDS, BUDGET_NANOS, () -> closed);
                if (!closed) pause.millis(PAUSE_MILLIS);
                note("Pre-warm: " + done + " rounds");
            } catch (InterruptedException e) {
                thread.interrupt();
            } catch (Throwable e) {
                debug.accept("Pre-warm: " + e); // also when closed: a failure is never dropped
            } finally {
                thread.setPriority(priority);
                last = nanos.getAsLong();
            }
        }
    }

    /** An operation ended: what it ran is compiled now. Any thread. */
    void operationDone() {
        last = nanos.getAsLong();
    }

    /** Nothing more is begun, and a run that is going on ends with its round. Any thread. */
    public void close() {
        closed = true;
    }

    private boolean fresh() {
        var then = last;
        return then != NEVER && nanos.getAsLong() - then < FRESH_NANOS;
    }

    private void note(String line) {
        if (!closed) debug.accept(line);
    }
}
