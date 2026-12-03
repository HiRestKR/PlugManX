package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.Reason;

import java.util.concurrent.CompletableFuture;

/**
 * A request whose plan was made before.
 */
record MadePlan(Plan made) implements Launcher.Request {
    @Override
    public CompletableFuture<Plan> plan() {
        return CompletableFuture.completedFuture(made);
    }

    @Override
    public Plan refused(Reason reason) {
        return Launcher.refused(made.op(), made.targets(), made.all(), made.options(), reason);
    }

    @Override
    public boolean planned(Plan plan) {
        return true;
    }
}
