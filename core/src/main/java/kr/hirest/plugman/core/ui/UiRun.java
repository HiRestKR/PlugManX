package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.PlanText;
import kr.hirest.plugman.core.wire.Launcher;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One confirmed operation in the line. It runs only when the plan made at its turn is the one that was confirmed. Any
 * thread.
 */
final class UiRun implements Launcher.Request {
    /**
     * How it was decided at its turn.
     */
    enum Decision {
        OPEN, RUNS, REFUSED, GONE, NOTHING, REPLANNED
    }

    private final UUID player;
    private final Plan shown;
    private final Function<UiRun, CompletableFuture<Plan>> planner;
    private final Consumer<UiRun> starts;
    private volatile Decision decision = Decision.OPEN;
    private volatile Plan plan;
    /**
     * The serial of the screen that says it runs; 0 before there was one. Main thread.
     */
    private long serial;
    private int ahead;

    /**
     * @param planner makes the fresh plan
     * @param starts  is told when the operation is about to run
     */
    UiRun(UUID player, Plan shown, Function<UiRun, CompletableFuture<Plan>> planner, Consumer<UiRun> starts) {
        this.player = player;
        this.shown = shown;
        this.planner = planner;
        this.starts = starts;
        plan = shown;
    }

    UUID player() {
        return player;
    }

    Plan shown() {
        return shown;
    }

    PluginId target() {
        return shown.targets().getFirst();
    }

    /**
     * The plan of its turn; before that the one that was shown.
     */
    Plan latest() {
        return plan;
    }

    Decision decision() {
        return decision;
    }

    boolean waits() {
        return decision == Decision.OPEN && ahead > 0;
    }

    int ahead() {
        return ahead;
    }

    void ahead(int count) {
        ahead = count;
    }

    long serial() {
        return serial;
    }

    void serial(long value) {
        serial = value;
    }

    Reason gone() {
        return Reason.of(MessageKey.ERROR_INVALID_PLUGIN, target().name());
    }

    @Override
    public CompletableFuture<Plan> plan() {
        return planner.apply(this);
    }

    @Override
    public Plan refused(Reason reason) {
        return Launcher.refused(shown.op(), shown.targets(), shown.all(), shown.options(), reason);
    }

    @Override
    public boolean planned(Plan fresh) {
        plan = fresh;
        if (fresh.refusal().isPresent()) decision = fresh.refusal().get().equals(gone()) ? Decision.GONE : Decision.REFUSED;
        else if (PlanText.members(fresh).isEmpty()) decision = Decision.NOTHING;
        else if (!fresh.fingerprint().equals(shown.fingerprint())) decision = Decision.REPLANNED;
        else decision = Decision.RUNS;
        if (decision != Decision.RUNS) return false;
        starts.accept(this);
        return true;
    }
}
