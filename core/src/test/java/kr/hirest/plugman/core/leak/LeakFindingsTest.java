package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the defects that the review of the leak tracker found; the number is the number of the finding.
 */
class LeakFindingsTest {
    private static final Holder HOLDER = new Holder("plugin B", "com.b.Cache.map -> Arena", true);

    @TempDir
    Path root;
    private LeakFixture fx;
    private int walks;
    private Supplier<List<Holder>> cheap = List::of;
    private Supplier<CompletableFuture<List<Holder>>> deep = () -> CompletableFuture.completedFuture(List.of(HOLDER));
    private LeakTracker tracker;

    @BeforeEach
    void setUp() {
        fx = new LeakFixture(root);
        tracker = new LeakTracker(fx.platform.tasks(), new LeakProbe() {
            @Override
            public List<Holder> cheap(UnloadTicket t) {
                return cheap.get();
            }

            @Override
            public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
                walks++;
                return deep.get();
            }
        }, fx.canaries, fx.platform.clock());
    }

    @AfterEach
    void noRuleWasBroken() {
        fx.platform.assertClean();
    }

    private void track(String... names) {
        for (var name : names) tracker.track(fx.ticket(name));
    }

    private CompletableFuture<List<LeakEntry>> probe() {
        var future = tracker.probeNow();
        fx.platform.tasks().runUntilIdle();
        return future;
    }

    // ---- 5 ----

    @Test
    void finding5anErrorOfADeepWalkIsRecordedAndTheQueueGoesOn() {
        deep = () -> {
            throw new NoClassDefFoundError("soft");
        };
        track("A", "B");
        fx.platform.tasks().advance(Duration.ofMinutes(6));
        assertEquals(2, walks);
        for (var entry : tracker.entries()) assertEquals("java.lang.NoClassDefFoundError", entry.probeFailure().orElseThrow());
        deep = () -> CompletableFuture.completedFuture(List.of(HOLDER));
        fx.platform.tasks().advance(Duration.ofHours(7));
        assertTrue(tracker.entries().stream().noneMatch(LeakEntry::watching), "every check was made");
        var later = probe();
        assertTrue(later.isDone());
        assertTrue(later.join().stream().allMatch(entry -> entry.holders().equals(List.of(HOLDER))));
    }

    @Test
    void finding5aDeepWalkWithoutAFutureOrWithoutAListIsAFailure() {
        for (Supplier<CompletableFuture<List<Holder>>> bad : List.<Supplier<CompletableFuture<List<Holder>>>>of(
            () -> null, () -> CompletableFuture.completedFuture(null))) {
            deep = bad;
            track("A");
            assertTrue(probe().isDone());
            assertEquals("java.lang.NullPointerException", tracker.entries().getFirst().probeFailure().orElseThrow());
        }
        deep = () -> CompletableFuture.completedFuture(List.of(HOLDER));
        track("B");
        assertEquals(List.of(HOLDER), probe().join().getFirst().holders());
    }

    @Test
    void finding5anErrorOfACheapProbeIsRecorded() {
        cheap = () -> {
            throw new StackOverflowError();
        };
        track("A");
        fx.platform.tasks().advance(Duration.ofSeconds(10));
        assertEquals("java.lang.StackOverflowError", tracker.entries().getFirst().probeFailure().orElseThrow());
        assertTrue(tracker.entries().getFirst().watching());
    }

    // ---- 6 ----

    @Test
    void finding6deepWalksStartOffTheMainThreadAlsoWhenAskedForOnIt() throws Exception {
        var onMain = new ArrayList<Boolean>();
        deep = () -> {
            onMain.add(fx.platform.tasks().onMain());
            return CompletableFuture.completedFuture(List.of());
        };
        track("A", "B");
        var future = fx.platform.tasks().callMain(tracker::probeNow);
        fx.platform.tasks().runUntilIdle();
        assertTrue(future.isDone());
        assertEquals(List.of(false, false), onMain);
    }

    @Test
    void finding6theFakeProbeRejectsADeepWalkOnMain() throws Exception {
        fx.tracker.track(fx.ticket("A"));
        fx.platform.tasks().callMain(fx.tracker::probeNow);
        fx.platform.tasks().runUntilIdle();
        assertEquals(1, fx.calls("deep").size());
        fx.platform.assertClean();
    }

    // ---- the request waits for a deep probe ----

    @Test
    void aRequestRunsTheDeepProbeEvenWhenTheScheduledCheapProbeRanJustBefore() {
        track("A");
        fx.platform.tasks().advance(Duration.ofSeconds(20));
        assertEquals(0, walks, "only the cheap probe is scheduled at 10 s");
        var request = probe();
        assertEquals(1, walks);
        assertTrue(request.isDone());
        assertEquals(List.of(HOLDER), request.join().getFirst().holders());
        probe();
        assertEquals(1, walks, "inside 30 s of the deep walk");
        fx.platform.tasks().advance(Duration.ofSeconds(31));
        probe();
        assertEquals(2, walks);
    }

    @Test
    void aCheapProbeAloneStillWaitsForTheGapAfterAnyProbe() {
        track("A");
        fx.platform.tasks().advance(Duration.ofSeconds(10));
        var asked = fx.calls("cheap").size();
        fx.platform.tasks().advance(Duration.ofSeconds(1));
        assertEquals(asked, fx.calls("cheap").size());
    }

    // ---- review L7 finding 11 ----

    @Test
    void closeCancelsTheWalkThatIsRunning() {
        var walk = new CompletableFuture<List<Holder>>();
        deep = () -> walk;
        track("A");
        probe();
        assertFalse(walk.isDone());
        tracker.close();
        assertTrue(walk.isCancelled());
    }

    @Test
    void givingUpCancelsTheWalkThatDidNotAnswer() {
        var walk = new CompletableFuture<List<Holder>>();
        deep = () -> walk;
        track("A");
        probe();
        fx.platform.tasks().advance(DeepProbes.GIVE_UP.plusSeconds(1));
        assertTrue(walk.isCancelled());
        assertFalse(tracker.entries().getFirst().probeFailure().isEmpty());
    }

    // ---- 10 ----

    @Test
    void finding10closeCompletesARunningWalkAndWhatWaits() {
        deep = CompletableFuture::new;
        track("A", "B");
        var future = probe();
        assertFalse(future.isDone());
        tracker.close();
        assertTrue(future.isDone());
        assertEquals(List.of(), future.join());
        assertTrue(tracker.probeNow().isDone());
    }

    @Test
    void finding10closeCompletesACheapProbeThatTheServerNeverRuns() {
        track("A");
        var future = tracker.probeNow();
        assertFalse(future.isDone());
        tracker.close();
        assertTrue(future.isDone(), "main was never reached");
    }

    @Test
    void finding10aWalkThatNeverAnswersIsGivenUp() {
        var first = new CompletableFuture<List<Holder>>();
        deep = () -> walks == 1 ? first : CompletableFuture.completedFuture(List.of(HOLDER));
        track("A", "B");
        var future = probe();
        fx.platform.tasks().advance(Duration.ofSeconds(14));
        assertFalse(future.isDone());
        fx.platform.tasks().advance(Duration.ofSeconds(2));
        assertTrue(future.isDone());
        assertEquals("java.util.concurrent.TimeoutException", tracker.entries().get(1).probeFailure().orElseThrow());
        assertEquals(List.of(HOLDER), tracker.entries().get(0).holders());
        first.complete(List.of(HOLDER));
        assertEquals(List.of(), tracker.entries().get(1).holders(), "too late");
    }

    // ---- 17 ----

    @Test
    void finding17aWatchHasOneWalkThatLaterRequestsJoin() {
        deep = () -> {
            var walk = new CompletableFuture<List<Holder>>();
            fx.platform.tasks().asyncLater(Duration.ofSeconds(10), () -> walk.complete(List.of()));
            return walk;
        };
        for (var i = 0; i < 20; i++) track("P" + i);
        var requests = new ArrayList<CompletableFuture<List<LeakEntry>>>();
        for (var i = 0; i < 5; i++) {
            requests.add(tracker.probeNow());
            fx.platform.tasks().advance(Duration.ofSeconds(31));
        }
        fx.platform.tasks().advance(Duration.ofMinutes(6));
        assertTrue(requests.stream().allMatch(CompletableFuture::isDone));
        assertTrue(walks < 60, "walks: " + walks);
    }

    @Test
    void finding17aRequestInsideTheGapWaitsForTheWalkThatIsPending() {
        var walk = new CompletableFuture<List<Holder>>();
        deep = () -> walk;
        track("A");
        probe();
        var second = probe();
        assertFalse(second.isDone());
        walk.complete(List.of(HOLDER));
        fx.platform.tasks().runUntilIdle();
        assertEquals(List.of(HOLDER), second.join().getFirst().holders());
        assertEquals(1, walks);
    }

    @Test
    void finding17theGapCountsFromTheEndOfTheWalk() {
        deep = () -> {
            var walk = new CompletableFuture<List<Holder>>();
            fx.platform.tasks().asyncLater(Duration.ofSeconds(10), () -> walk.complete(List.of()));
            return walk;
        };
        track("A");
        tracker.probeNow();
        fx.platform.tasks().advance(Duration.ofSeconds(35));
        probe();
        assertEquals(1, walks, "25 s after the walk");
        fx.platform.tasks().advance(Duration.ofSeconds(6));
        probe();
        assertEquals(2, walks);
    }
}
