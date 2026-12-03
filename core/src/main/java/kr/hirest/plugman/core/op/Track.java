package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Result;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TRACK of one bundle, off the main thread: leak tracking of every unloaded class loader, capture of the jars that run
 * now, unpinning, the report. Runs once; at shutdown it runs on the thread that stops, and the scheduled call is then a
 * no-op. Nothing here may throw. The moment the captures are over, successful or not, {@code captured} is told, so that
 * a PREPARE that waits for them goes on.
 */
final class Track implements Runnable {
    private final BundleState s;
    private final List<PluginInfo> kept;
    private final Result result;
    private final Runnable captured;
    private final AtomicBoolean ran = new AtomicBoolean();

    Track(BundleState s, List<PluginInfo> kept, Result result, Runnable captured) {
        this.s = s;
        this.kept = kept;
        this.result = result;
        this.captured = captured;
    }

    @Override
    public void run() {
        if (!ran.compareAndSet(false, true)) return;
        var env = s.env;
        try {
            s.ledger.tickets.forEach(ticket -> s.guard("leaks", () -> env.leaks().track(ticket)));
            if (!s.run.ownerStopping()) kept.forEach(info -> s.guard("capture", () -> env.store().captureRunning(info)));
            s.guard("copies", s.copies::flush);
        } finally {
            captured.run();
        }
        s.guard("unpin", () -> {
            s.sources.release();
            s.files.release();
        });
        s.guard("report", () -> env.reports().write(s.plan, result));
        if (!s.run.ownerStopping()) s.guard("prune", env.store()::prune);
    }
}
