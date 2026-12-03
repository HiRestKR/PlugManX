package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.PreparedJar;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What the steps of one bundle share: the plan, the collected results, the prepared jars, the sets that say which plugin
 * is down, dirty (unloaded and not yet known quiet) or loaded, and the helpers that wrap every call into foreign code.
 * The steps themselves are in {@link Gate}, {@link Changes}, {@link Rollback} and {@link Finishing}, driven by
 * {@link BundleRun}. Main thread, except what PREPARE shares with it: the book, the sources, the update journal, the
 * problem and the concurrent sets, each safe on its own.
 */
final class BundleState {
    enum Phase { PREPARING, GATE, QUIET, UP, ROLLBACK_PREPARING, ROLLBACK_LOAD, DATA, DATA_WAIT, FINISH, REFUSING, DONE }

    enum Next { NOW, TICK, WAIT }

    private static final long SAME_TICK_NANOS = 25_000_000L;

    @FunctionalInterface
    interface EngineCall<T> {
        T call() throws EngineException;
    }

    /**
     * The value of an engine call, or why it failed.
     */
    record Attempt<T>(T value, Fault fault) {
        boolean ok() {
            return fault == null;
        }
    }

    final OperationEnv env;
    final BundleRun self;
    final OperationRun run;
    final Plan plan;
    final int index;
    final StepClock clock;
    final Ledger ledger = new Ledger();
    final PreparedBook book = new PreparedBook();
    final UpdateFiles files;
    final Rollback rollback;
    final Gate gate;
    final Changes changes;
    final Finishing finishing;
    final Sources sources;
    final Copies copies;
    final PlanStamps stamps;
    final Set<PluginId> damaged = ConcurrentHashMap.newKeySet();
    final Set<PluginId> unstored = ConcurrentHashMap.newKeySet();
    final Map<PluginId, Path> loadedFrom = new ConcurrentHashMap<>();
    final Map<PluginId, Optional<PluginInfo>> before = new LinkedHashMap<>();
    final Set<PluginId> downed = new LinkedHashSet<>();
    final Set<PluginId> dirty = new LinkedHashSet<>();
    final Set<PluginId> loadedNow = new LinkedHashSet<>();
    final Begun begun = new Begun(this);
    final Set<PluginId> leftover = new LinkedHashSet<>();
    final Set<PluginId> asked = new HashSet<>();
    final AtomicReference<Reason> problem = new AtomicReference<>();
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final List<PreparedJar> late = new ArrayList<>();
    volatile boolean prepareDone;
    volatile boolean stopMode;
    volatile boolean pastGate;
    Phase phase = Phase.PREPARING;
    boolean pumping;
    boolean serverStopping;
    boolean hooked;
    boolean crashed;
    boolean fatal;
    boolean upFailed;
    PluginId culprit;
    String opId;
    Set<PluginId> quietPending = new LinkedHashSet<>();
    Phase quietNext;
    long quietSince;
    long lastAsk;

    BundleState(OperationEnv env, BundleRun self, OperationRun run, Plan plan, int index, PlanStamps stamps) {
        this.env = env;
        this.self = self;
        this.run = run;
        this.plan = plan;
        this.index = index;
        this.stamps = stamps;
        sources = new Sources(env.store());
        copies = new Copies(env.store(), env.platform().tasks(), plan);
        clock = new StepClock(env.nanos());
        files = new UpdateFiles(env.store(), env.platform().pluginsDirectory(), env.platform().updateDirectory(), env.platform().dataDirectory(), env.console(),
            env.platform().inspector());
        rollback = new Rollback(this);
        gate = new Gate(this);
        changes = new Changes(this);
        finishing = new Finishing(this);
    }

    // ---- scheduling and PREPARE ----

    /**
     * Asks for one main task that continues the bundle. Never more than one is waiting, so a tick runs the bundle once.
     */
    void schedule() {
        if (!scheduled.compareAndSet(false, true)) return;
        try {
            env.platform().tasks().main(() -> {
                scheduled.set(false);
                asked.clear();
                self.pump();
            });
        } catch (Throwable t) {
            scheduled.set(false);
            hookFailed("schedule", t);
        }
    }

    void problem(Reason reason) {
        problem.compareAndSet(null, reason);
        schedule();
    }

    boolean hasProblem() {
        return problem.get() != null;
    }

    void settleIfDone() {
        if (hasProblem() || (prepareDone && book.settled())) schedule();
    }

    /**
     * Discards jars that arrived after the book was closed. Normally on the main thread. When no main task can be
     * scheduled any more (the plugin is being disabled), last resort: on the arriving thread. Shutdown discards what is
     * there already with {@link #drainLate}.
     */
    void discardLater(List<PreparedJar> jars) {
        synchronized (late) {
            late.addAll(jars);
        }
        try {
            env.platform().tasks().main(this::drainLate);
        } catch (Throwable t) {
            drainLate();
        }
    }

    void drainLate() {
        List<PreparedJar> take;
        synchronized (late) {
            take = new ArrayList<>(late);
            late.clear();
        }
        take.forEach(this::discard);
    }

    // ---- shared steps and helpers ----

    Next beginQuiet(Phase next) {
        quietPending = new LinkedHashSet<>(dirty);
        quietSince = env.nanos().getAsLong();
        quietNext = next;
        phase = Phase.QUIET;
        return Next.NOW;
    }

    /**
     * Whether plugins were asked for quiet in the tick that runs now, as far as core can tell: {@code Tasks} has no tick
     * number, so an ask less than half a tick ago counts as this tick. Used at shutdown only, where the next main task
     * of the bundle will not come: a plugin asked in an earlier tick is asked once more (K23), one asked in this tick
     * is not (K10).
     */
    boolean askedThisTick() {
        try {
            return !asked.isEmpty() && env.nanos().getAsLong() - lastAsk < SAME_TICK_NANOS;
        } catch (Throwable t) {
            return true;
        }
    }

    void discardBook() {
        for (var jar : book.close()) discard(jar);
    }

    void discard(PreparedJar jar) {
        try {
            env.platform().engine().discard(jar);
        } catch (Throwable t) {
            ledger.residues.add(plain(Reason.of(MessageKey.RESIDUE_STEP_FAILED, MessageKey.CLEAN_DISCARD, Fault.text(t))));
        } finally {
            guard("copies", () -> copies.discarded(jar));
        }
    }

    <T> Attempt<T> attempt(Step step, PluginId id, EngineCall<T> call) {
        try {
            var value = call.call();
            if (value == null) return new Attempt<>(null, Fault.unknown(step, id, new NullPointerException("the engine returned nothing")));
            return new Attempt<>(value, null);
        } catch (EngineException e) {
            return new Attempt<>(null, Fault.of(e));
        } catch (Throwable t) {
            return new Attempt<>(null, Fault.unknown(step, id, t));
        }
    }

    /**
     * Runs a call into foreign code (hooks, state, store). What it throws is recorded and never stops the bundle.
     */
    void guard(String what, Runnable call) {
        try {
            call.run();
        } catch (Throwable t) {
            hookFailed(what, t);
        }
    }

    Optional<PluginInfo> listed(PluginId id) {
        try {
            var info = env.platform().plugin(id);
            return info == null ? Optional.empty() : info;
        } catch (Throwable t) {
            hookFailed("plugin", t);
            return Optional.empty();
        }
    }

    void hookFailed(String hook, Throwable e) {
        env.console().accept(Reason.of(MessageKey.HOOK_FAILED, hook, Fault.text(e)));
        ledger.residues.add(plain(Reason.of(MessageKey.HOOK_FAILED, hook, Fault.text(e))));
    }

    OpOptions plainOptions() {
        return new OpOptions(false, false, plan.options().dependents());
    }

    boolean loads() {
        return !plan.loadOrder().isEmpty() && plan.op() != Op.UNLOAD && plan.op() != Op.DISABLE;
    }

    List<PluginId> members() {
        var all = new LinkedHashSet<>(plan.loadOrder());
        all.addAll(plan.unloadOrder());
        return new ArrayList<>(all);
    }

    String plain(Reason reason) {
        return env.messages().plain(reason);
    }

    String text(MessageKey key, Object... args) {
        return env.messages().plain(key, args);
    }

    void addCounts(List<CleanCount> counts) {
        if (counts != null) ledger.counts.addAll(counts);
    }
}
