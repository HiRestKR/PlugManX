package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.op.Operations;
import kr.hirest.plugman.core.report.ReportRef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * The line behind {@link Launcher}: one head that is planned and runs, at most 16 that wait. Any thread; the lock guards
 * the line only, nothing outside is called under it.
 */
final class RequestQueue {
    private static final Logger LOG = LoggerFactory.getLogger(RequestQueue.class);

    private static final class Entry {
        final Launcher.Request request;
        final CompletableFuture<Result> result = new CompletableFuture<>();
        final CompletableFuture<Optional<ReportRef>> report = new CompletableFuture<>();
        /**
         * Whoever sets it decides what becomes of the request: the plan that arrived, or the end.
         */
        final AtomicBoolean decided = new AtomicBoolean();

        Entry(Launcher.Request request) {
            this.request = request;
        }
    }

    private final Operations operations;
    private final ReportLinks links;
    private final BooleanSupplier closed;
    private final Object lock = new Object();
    private final Deque<Entry> waiting = new ArrayDeque<>();
    private Entry head;
    private boolean opened;

    RequestQueue(Operations operations, ReportLinks links, BooleanSupplier closed) {
        this.operations = operations;
        this.links = links;
        this.closed = closed;
    }

    Launcher.Launch submit(Launcher.Request request) {
        var entry = new Entry(request);
        Reason refusal = null;
        int ahead;
        synchronized (lock) {
            waiting.removeIf(other -> other.result.isDone());
            ahead = waiting.size() + (head != null || operations.busy() ? 1 : 0);
            if (closed.getAsBoolean()) refusal = Reason.of(MessageKey.ERROR_STOPPING);
            else if (waiting.size() + (head == null ? 0 : 1) > Operations.QUEUE_LIMIT)
                refusal = Reason.of(MessageKey.ERROR_QUEUE_FULL, Integer.toString(Operations.QUEUE_LIMIT));
            else waiting.add(entry);
        }
        if (refusal != null) {
            entry.decided.set(true);
            refuse(entry, refusal);
        } else {
            entry.result.whenComplete((value, error) -> withdrawn(entry));
            pump();
        }
        return new Launcher.Launch(ahead, entry.result, entry.report);
    }

    /**
     * The running plugins are recorded: the line starts to move.
     */
    void open() {
        synchronized (lock) {
            opened = true;
        }
        pump();
    }

    /**
     * An operation may have ended, also one that others started.
     */
    void pump() {
        Entry next;
        synchronized (lock) {
            if (!opened || head != null || operations.busy()) return;
            do next = waiting.poll(); while (next != null && next.result.isDone());
            head = next;
        }
        if (next != null) plan(next);
    }

    /**
     * Refuses what has not started. Call it after {@link Operations#shutdown}, with {@code closed} set.
     */
    void close() {
        var left = new ArrayList<Entry>();
        synchronized (lock) {
            if (head != null) left.add(head);
            left.addAll(waiting);
            waiting.clear();
        }
        for (var entry : left) if (entry.decided.compareAndSet(false, true)) refuse(entry, Reason.of(MessageKey.ERROR_STOPPING));
    }

    // ---- the head ----

    private void plan(Entry entry) {
        CompletableFuture<Plan> planning;
        try {
            planning = entry.request.plan();
        } catch (Throwable t) {
            planning = CompletableFuture.failedFuture(t);
        }
        planning.whenComplete((plan, error) -> planned(entry, plan, error));
    }

    private void planned(Entry entry, Plan plan, Throwable error) {
        try {
            if (error == null && plan.refusal().isEmpty() && operations.busy() && !closed.getAsBoolean()) {
                again(entry);
                return;
            }
            if (!entry.decided.compareAndSet(false, true)) return;
            if (closed.getAsBoolean()) {
                // also when the plan failed: the server takes no task any more
                refuse(entry, Reason.of(MessageKey.ERROR_STOPPING));
            } else if (error != null) {
                LOG.error("Cannot plan an operation", error);
                refuse(entry, Reason.of(MessageKey.ERROR_INTERNAL, String.valueOf(error.getMessage() == null ? error : error.getMessage())));
            } else if (plan.refusal().isPresent()) {
                tell(entry, plan);
                run(entry, plan);
            } else if (tell(entry, plan)) {
                run(entry, plan);
            } else {
                giveBack(entry);
            }
        } catch (Throwable t) {
            LOG.error("Cannot start an operation", t);
            entry.result.completeExceptionally(t);
            giveBack(entry);
        }
    }

    /**
     * Somebody started an operation directly while this one was planned: its plan is worth nothing any more.
     */
    private void again(Entry entry) {
        synchronized (lock) {
            head = null;
            if (!entry.decided.get()) waiting.addFirst(entry);
        }
        pump();
    }

    private static boolean tell(Entry entry, Plan plan) {
        try {
            return entry.request.planned(plan);
        } catch (Throwable t) {
            LOG.error("The sender of an operation broke", t);
            return false;
        }
    }

    private void refuse(Entry entry, Reason reason) {
        Plan plan;
        try {
            plan = entry.request.refused(reason);
        } catch (Throwable t) {
            LOG.error("The sender of an operation broke", t);
            entry.result.completeExceptionally(t);
            giveBack(entry);
            return;
        }
        tell(entry, plan);
        run(entry, plan);
    }

    private void run(Entry entry, Plan plan) {
        var expected = links.expect(plan);
        CompletableFuture<Result> run;
        try {
            run = operations.run(plan);
        } catch (Throwable t) {
            run = CompletableFuture.failedFuture(t);
        }
        var started = run;
        entry.result.whenComplete((value, error) -> {
            if (entry.result.isCancelled()) started.cancel(false);
        });
        started.whenComplete((value, error) -> {
            if (error == null) entry.result.complete(value);
            else entry.result.completeExceptionally(error);
            links.finished(expected, value);
            expected.report.thenAccept(entry.report::complete);
            release(entry);
        });
    }

    /**
     * The sender cancelled before anything was decided.
     */
    private void withdrawn(Entry entry) {
        if (!entry.decided.compareAndSet(false, true)) return;
        entry.report.complete(Optional.empty());
        release(entry);
    }

    private void giveBack(Entry entry) {
        entry.result.cancel(false);
        entry.report.complete(Optional.empty());
        release(entry);
    }

    private void release(Entry entry) {
        synchronized (lock) {
            if (head == entry) head = null;
        }
        pump();
    }
}
