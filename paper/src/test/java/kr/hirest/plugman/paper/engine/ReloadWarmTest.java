package kr.hirest.plugman.paper.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When the code of a reload is made ready, how often, and that nothing it does reaches the operation. */
class ReloadWarmTest {
    private static final long SECOND = 1_000_000_000L;

    private final AtomicLong clock = new AtomicLong(5 * SECOND);
    private final List<String> log = new ArrayList<>();
    private final List<Long> pauses = new ArrayList<>();
    private final List<Integer> priorities = new ArrayList<>();
    private BooleanSupplier stop;
    private RuntimeException failure;
    private Error breakdown;

    private ReloadWarm warm() {
        return new ReloadWarm((rounds, budget, stopped) -> {
            stop = stopped;
            priorities.add(Thread.currentThread().getPriority());
            log.add("rounds " + rounds + " in " + budget / 1_000_000 + " ms");
            if (failure != null) throw failure;
            if (breakdown != null) throw breakdown;
            return rounds;
        }, clock::get, pauses::add, log::add);
    }

    @Test
    void theRoundsRunBoundedAtLowPriorityThenTheCompilerGetsAMoment() {
        var priority = Thread.currentThread().getPriority();
        warm().beforeMain();
        assertEquals(List.of("rounds 20 in 400 ms", "Pre-warm: 20 rounds"), log);
        assertEquals(List.of(30L), pauses);
        assertEquals(List.of(Thread.MIN_PRIORITY), priorities);
        assertEquals(priority, Thread.currentThread().getPriority(), "the thread is not ours");
    }

    @Test
    void aWarmUpOrAnOperationAMinuteAgoMakesItSkip() {
        var warm = warm();
        warm.beforeMain();
        clock.addAndGet(59 * SECOND);
        warm.beforeMain();
        assertEquals(1, pauses.size());
        clock.addAndGet(2 * SECOND);
        warm.beforeMain();
        assertEquals(2, pauses.size(), "after 61 s the code may be gone");
        clock.addAndGet(50 * SECOND);
        warm.operationDone();
        clock.addAndGet(59 * SECOND);
        warm.beforeMain();
        assertEquals(2, pauses.size(), "an operation 59 s ago counts as well");
        clock.addAndGet(2 * SECOND);
        warm.beforeMain();
        assertEquals(3, pauses.size());
    }

    @Test
    void anOperationBeforeTheFirstWarmUpIsEnoughToSkip() {
        var warm = warm();
        warm.operationDone();
        warm.beforeMain();
        assertEquals(List.of(), log);
        assertEquals(List.of(), pauses);
    }

    @Test
    void aFailureIsNotedForDebuggingAndNothingElseHappens() {
        failure = new IllegalStateException("broken");
        var warm = warm();
        warm.beforeMain();
        assertEquals(List.of("rounds 20 in 400 ms", "Pre-warm: java.lang.IllegalStateException: broken"), log);
        assertEquals(List.of(), pauses, "nothing was compiled to wait for");
        assertEquals(Thread.NORM_PRIORITY, Thread.currentThread().getPriority());
        warm.beforeMain();
        assertEquals(2, log.size(), "a try that failed is not made again within the minute");
    }

    @Test
    void aLinkageErrorOrAnythingElseThatIsThrownIsNotedToo() {
        breakdown = new NoClassDefFoundError("gone");
        warm().beforeMain();
        assertEquals("Pre-warm: java.lang.NoClassDefFoundError: gone", log.getLast());
    }

    @Test
    void afterTheEndNothingRunsNothingIsSaidAndARunThatGoesOnIsToldToStop() {
        var warm = warm();
        warm.beforeMain();
        warm.close();
        clock.addAndGet(100 * SECOND);
        warm.beforeMain();
        assertEquals(2, log.size());
        assertTrue(stop.getAsBoolean());

        var other = warm();
        other.close();
        other.beforeMain();
        assertEquals(2, log.size());
    }

    @Test
    void aRunThatIsStoppedMeanwhileSaysAndWaitsNothing() {
        var many = new ArrayList<String>();
        var holder = new ReloadWarm[1];
        holder[0] = new ReloadWarm((rounds, budget, stopped) -> {
            holder[0].close();
            assertTrue(stopped.getAsBoolean());
            return 1;
        }, clock::get, pauses::add, many::add);
        holder[0].beforeMain();
        assertEquals(List.of(), many);
        assertEquals(List.of(), pauses);
    }

    @Test
    void anInterruptedWaitKeepsTheInterruptAndEndsTheWarmUp() {
        var warm = new ReloadWarm((rounds, budget, stopped) -> rounds, clock::get, millis -> {
            throw new InterruptedException("stop");
        }, log::add);
        try {
            warm.beforeMain();
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(List.of(), log);
        } finally {
            assertTrue(Thread.interrupted());
        }
    }

    // ---- the engine ----

    @Test
    void theEngineAsksOnlyOffTheMainThreadAndSurvivesWhatItIsGiven() {
        var rig = new EngineRig();
        var asked = new ArrayList<String>();
        var engine = rig.engine(new ReloadWarm((rounds, budget, stopped) -> {
            asked.add("asked");
            throw new IllegalStateException("cold");
        }, clock::get, pauses::add, asked::add));
        rig.main = true;
        engine.warmBeforeMain();
        assertEquals(List.of(), asked, "on the main thread it costs what it saves");
        rig.main = false;
        engine.warmBeforeMain();
        assertEquals(List.of("asked", "Pre-warm: java.lang.IllegalStateException: cold"), asked);
        engine.stopWarming();
        clock.addAndGet(100 * SECOND);
        engine.warmBeforeMain();
        assertEquals(2, asked.size());
    }
}
