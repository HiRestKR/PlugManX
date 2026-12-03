package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.Plan;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Plans that are only looked at. What is asked before {@link #open} is started by it, in the order asked; after the end
 * every plan is a refusal. Any thread; no lock is held while a plan is started.
 */
final class Previews {
    private final BooleanSupplier closed;
    private final Queue<Runnable> waiting = new ArrayDeque<>();
    private boolean opened;

    Previews(BooleanSupplier closed) {
        this.closed = closed;
    }

    CompletableFuture<Plan> ask(Supplier<CompletableFuture<Plan>> planning, Supplier<Plan> refused) {
        var out = new CompletableFuture<Plan>();
        Runnable job = () -> start(planning, refused, out);
        synchronized (waiting) {
            if (!opened) {
                waiting.add(job);
                return out;
            }
        }
        job.run();
        return out;
    }

    private void start(Supplier<CompletableFuture<Plan>> planning, Supplier<Plan> refused, CompletableFuture<Plan> out) {
        if (closed.getAsBoolean()) {
            out.complete(refused.get());
            return;
        }
        planning.get().whenComplete((plan, error) -> {
            if (error == null) out.complete(plan);
            else out.completeExceptionally(error);
        });
    }

    /**
     * Also for the end: what waits is refused then.
     */
    void open() {
        while (true) {
            Runnable next;
            synchronized (waiting) {
                next = waiting.poll();
                if (next == null) {
                    opened = true;
                    return;
                }
            }
            next.run();
        }
    }
}
