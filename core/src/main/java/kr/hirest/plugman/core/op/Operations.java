package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Runs plans one at a time. A plan that arrives while one runs waits in a first-in-first-out queue of 16; the 17th is
 * refused. The slot is released after POST of the last bundle, before TRACK, so that a listener of the post event may
 * queue the next operation. Safe from any thread.
 *
 * <p>{@code lock} guards the queue, the running operation and the stopped flag, and nothing else: while it is held only
 * these fields are read and written, never the platform, the engine, a hook, the store or a future.
 *
 * <p>States of a bundle, thread and what ends each: see {@link BundleRun}.
 */
public final class Operations {
    /**
     * Operations that wait behind the running one.
     */
    public static final int QUEUE_LIMIT = 16;
    private static final Duration TRACK_WAIT = Duration.ofSeconds(2);

    /**
     * The TRACK of a bundle: runs once, whoever calls first, and lets shutdown wait for a run on another thread.
     */
    private final class Tracked implements Runnable {
        private final Runnable track;
        private final AtomicBoolean started = new AtomicBoolean();
        private final CountDownLatch done = new CountDownLatch(1);

        Tracked(Runnable track) {
            this.track = track;
        }

        @Override
        public void run() {
            if (!started.compareAndSet(false, true)) return;
            try {
                track.run();
            } finally {
                pendingTracks.remove(this);
                done.countDown();
            }
        }

        boolean await(long nanos) {
            try {
                return done.await(Math.max(0, nanos), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private final OperationEnv env;
    private final PendingCaptures captures = new PendingCaptures();
    private final Set<Tracked> pendingTracks = ConcurrentHashMap.newKeySet();
    private final Object lock = new Object();
    private final ArrayDeque<OperationRun> queue = new ArrayDeque<>();
    private OperationRun running;
    private volatile boolean stopped;

    public Operations(OperationEnv env) {
        this.env = env;
    }

    /**
     * Takes the plan: runs it now, queues it, or answers at once with a refused result (queue full, shutting down, or the
     * plan itself is a refusal). Cancel it with {@link #cancel} or by cancelling the returned future.
     */
    public CompletableFuture<Result> run(Plan plan) {
        var future = new CompletableFuture<Result>();
        OperationRun made = null;
        Reason refusal = null;
        try {
            made = plan.refusal().isPresent() ? null : new OperationRun(env, this, plan, future);
        } catch (Throwable t) {
            refusal = Reason.of(MessageKey.ERROR_INTERNAL, Fault.text(t));
        }
        OperationRun start = null;
        synchronized (lock) {
            if (refusal != null) {
                // the run could not be made
            } else if (stopped) {
                refusal = Reason.of(MessageKey.ERROR_STOPPING);
            } else if (plan.refusal().isPresent()) {
                refusal = plan.refusal().get();
            } else if (running == null) {
                running = start = made;
            } else if (queue.size() >= QUEUE_LIMIT) {
                refusal = Reason.of(MessageKey.ERROR_QUEUE_FULL, Integer.toString(QUEUE_LIMIT));
            } else {
                queue.add(made);
            }
        }
        if (refusal != null) refuse(plan, refusal, future);
        if (start != null) start.start();
        future.whenComplete((result, error) -> {
            if (future.isCancelled()) cancel(future);
        });
        return future;
    }

    /**
     * The times of an operation that never was, taken as those of a real one. Any thread.
     */
    public static List<StepTiming> rehearsedTimings(PluginId plugin) {
        var clock = new StepClock(System::nanoTime);
        try (var step = clock.enter(Step.CLEAN, plugin); var code = clock.pluginCode(Step.CLEAN, plugin)) {
            clock.waited(Step.QUIET, plugin, 0);
        }
        clock.async(Step.PREPARE, plugin, 0);
        return clock.timings();
    }

    /**
     * Whether an operation holds the slot.
     */
    public boolean busy() {
        synchronized (lock) {
            return running != null;
        }
    }

    /**
     * The running operation as text: its name and plugin.
     */
    public Optional<String> runningText() {
        OperationRun run;
        synchronized (lock) {
            run = running;
        }
        if (run == null) return Optional.empty();
        var op = PlainTextComponentSerializer.plainText().serialize(env.messages().name(run.plan().op()));
        return Optional.of(op + " " + subject(run.plan()));
    }

    /**
     * Cancels an operation that waits, or a running one at any moment before SAVE, also while a prepare has not answered
     * (the jar that arrives later is discarded). After SAVE it is too late and the operation runs to its end.
     *
     * @return whether it was found
     */
    public boolean cancel(CompletableFuture<Result> future) {
        OperationRun found = null;
        boolean queued = false;
        synchronized (lock) {
            if (running != null && running.future() == future) {
                found = running;
            } else {
                for (var run : queue) {
                    if (run.future() == future) {
                        found = run;
                        queued = queue.remove(run);
                        break;
                    }
                }
            }
        }
        if (found == null) return false;
        found.cancel();
        if (queued) refuse(found.plan(), Reason.of(MessageKey.ERROR_CANCELLED), future);
        return true;
    }

    /**
     * For onDisable on the main thread: refuses what waits, ends the running bundle at once (see contract C1, last
     * line) and writes the reports before it returns. Every future is completed. Nothing new is accepted afterwards.
     * It waits at most 2 s for an update install and at most 2 s for a TRACK that already runs on another thread; what
     * is not finished by then finishes on its own thread, and a console line says so.
     */
    public void shutdown() {
        List<OperationRun> waiting;
        OperationRun current;
        synchronized (lock) {
            stopped = true;
            waiting = new ArrayList<>(queue);
            queue.clear();
            current = running;
        }
        waiting.forEach(run -> refuse(run.plan(), Reason.of(MessageKey.ERROR_STOPPING), run.future()));
        if (current != null) current.shutdown();
        var end = System.nanoTime() + TRACK_WAIT.toNanos();
        for (var track : List.copyOf(pendingTracks)) {
            track.run();
            if (!track.await(end - System.nanoTime()))
                env.console().accept(Reason.of(MessageKey.HOOK_TRACK_TIMEOUT, Long.toString(TRACK_WAIT.toSeconds())));
        }
    }

    // ---- for OperationRun ----

    /**
     * Registers the TRACK of a bundle, so that shutdown can run what has not run yet.
     */
    Runnable track(Runnable track) {
        var tracked = new Tracked(track);
        pendingTracks.add(tracked);
        return tracked;
    }

    boolean stopping() {
        return stopped;
    }

    /**
     * Off the main thread, at start, before the first operation: settles an update that a crash interrupted.
     */
    public void recoverUpdates() {
        UpdateRecovery.run(env.store(), env.platform().dataDirectory(), env.console());
    }

    PendingCaptures captures() {
        return captures;
    }

    Instant now() {
        try {
            return env.clock().instant();
        } catch (Throwable t) {
            return Instant.EPOCH;
        }
    }

    /**
     * Frees the slot and starts the next operation that waits. One that cannot start ends on its own, with its own
     * result, and never holds up the queue.
     */
    void release(OperationRun run) {
        OperationRun next = null;
        synchronized (lock) {
            if (running == run) running = null;
            while (running == null && !queue.isEmpty() && !stopped) {
                var candidate = queue.poll();
                if (candidate.future().isDone()) continue;
                running = next = candidate;
            }
        }
        if (next == null) return;
        try {
            next.start();
        } catch (Throwable t) {
            next.broke(t);
        }
    }

    void line(Plan plan, Result result) {
        try {
            var ms = result.timings().stream().filter(t -> !t.pluginCode()).mapToLong(StepTiming::mainNanos).sum() / 1_000_000;
            env.resultLine().accept("PLUGMAN-RESULT op=" + result.op().name().toLowerCase(Locale.ROOT) + " plugin=" + subject(plan)
                + " ok=" + result.success() + " rolledBack=" + result.rolledBack() + " ms=" + ms);
        } catch (Throwable t) {
            env.console().accept(Reason.of(MessageKey.HOOK_FAILED, "result line", Fault.text(t)));
        }
    }

    /**
     * The {@code plugin=} part of the result line: the targets, {@code all}, or {@code -} for a plan that names nothing
     * (a refusal before any plugin was found). Never {@code *} (contract K20).
     */
    static String subject(Plan plan) {
        if (plan.all()) return "all";
        return plan.targets().isEmpty() ? "-" : plan.targets().stream().map(PluginId::name).collect(Collectors.joining(","));
    }

    private void refuse(Plan plan, Reason reason, CompletableFuture<Result> future) {
        var result = Results.refused(env, plan.op(), plan, reason, now());
        line(plan, result);
        future.complete(result);
    }
}
