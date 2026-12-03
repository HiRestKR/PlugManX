package kr.hirest.plugman.core.leak;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.UnloadTicket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LeakTrackerTest {
    private static final Holder HOLDER = new Holder("plugin B", "com.b.Cache.map -> Arena", true);
    private static final Holder DEEP = new Holder("thread pool-3", "Runnable of the old plugin", false);

    @TempDir
    Path root;
    LeakFixture fx;

    @BeforeEach
    void setUp() {
        fx = new LeakFixture(root);
    }

    @Test
    void collectedIsSeenAtTheFirstCheckAfterTheLoaderIsGone() {
        var ticket = fx.ticket("A");
        fx.tracker.track(ticket);
        fx.platform.tasks().advance(Duration.ofSeconds(5));
        assertEquals(Verdict.WAITING, fx.tracker.entries().getFirst().verdict());
        fx.collect(ticket);
        fx.platform.tasks().advance(Duration.ofSeconds(6));
        var entry = fx.tracker.entries().getFirst();
        assertEquals(Verdict.COLLECTED, entry.verdict());
        assertEquals(10, entry.seconds());
        assertFalse(entry.watching());
        assertEquals(List.of(), fx.calls("cheap"));
    }

    @Test
    void aLoaderThatIsGoneWhenTheCheckComesLaterIsSeenAtTheNextScheduledTime() {
        var ticket = fx.ticket("A");
        fx.tracker.track(ticket);
        fx.platform.tasks().advance(Duration.ofSeconds(31));
        fx.collect(ticket);
        fx.platform.tasks().advance(Duration.ofSeconds(30));
        assertEquals(60, fx.tracker.entries().getFirst().seconds());
    }

    @Test
    void waitingAndTheCheapProbeAtTenSecondsAndTheDeepProbeAtFiveMinutes() {
        fx.platform.leakProbe().cheap("A", HOLDER).deep("A", DEEP);
        fx.tracker.track(fx.ticket("A"));
        var tasks = fx.platform.tasks();
        tasks.advance(Duration.ofSeconds(9));
        assertEquals(0, fx.calls("cheap").size());
        tasks.advance(Duration.ofSeconds(1));
        assertEquals(1, fx.calls("cheap").size());
        assertEquals(List.of(HOLDER), fx.tracker.entries().getFirst().holders());
        tasks.advance(Duration.ofMinutes(4).plusSeconds(49));
        assertEquals(1, fx.calls("cheap").size());
        assertEquals(0, fx.calls("deep").size());
        tasks.advance(Duration.ofSeconds(1));
        assertEquals(2, fx.calls("cheap").size());
        assertEquals(1, fx.calls("deep").size());
        assertEquals(List.of(HOLDER, DEEP), fx.tracker.entries().getFirst().holders());
        assertTrue(fx.tracker.entries().getFirst().probed());
        tasks.advance(Duration.ofHours(7));
        assertEquals(2, fx.calls("cheap").size());
        assertEquals(1, fx.calls("deep").size());
        var entry = fx.tracker.entries().getFirst();
        assertEquals(Verdict.WAITING, entry.verdict());
        assertFalse(entry.watching());
        fx.platform.assertClean();
    }

    @Test
    void suspectNeedsTwoCanariesThatWereReleasedAfterTheUnload() {
        var ticket = fx.ticket("A");
        fx.tracker.track(ticket);
        assertEquals(2, fx.canaries.released.size());
        fx.canaries.collect(0, 1);
        assertEquals(Verdict.WAITING, fx.tracker.entries().getFirst().verdict());
        fx.canaries.collect(1, 2);
        assertEquals(Verdict.SUSPECT, fx.tracker.entries().getFirst().verdict());
        fx.collect(ticket);
        assertEquals(Verdict.COLLECTED, fx.tracker.entries().getFirst().verdict());
    }

    @Test
    void timeAndProbesNeverMakeAnEntrySuspect() {
        fx.platform.leakProbe().cheap("A", HOLDER).deep("A", DEEP);
        fx.tracker.track(fx.ticket("A"));
        fx.platform.tasks().advance(Duration.ofHours(7));
        fx.tracker.probeNow();
        fx.platform.tasks().runUntilIdle();
        assertEquals(Verdict.WAITING, fx.tracker.entries().getFirst().verdict());
    }

    @Test
    void whenLoaderAndCanariesAreGoneTheVerdictIsCollectedNotSuspect() {
        var ticket = fx.ticket("A");
        fx.tracker.track(ticket);
        fx.collect(ticket);
        fx.canaries.collect(0, 2);
        assertEquals(Verdict.COLLECTED, fx.tracker.entries().getFirst().verdict());
    }

    @Test
    void aTicketWithoutLoadersIsNotWatched() {
        fx.tracker.track(new UnloadTicket(new PluginId("A"), "1.0", fx.root, List.of(), List.of(), List.of()));
        assertEquals(List.of(), fx.tracker.entries());
        assertEquals(0, fx.canaries.calls);
    }

    @Test
    void everyLoaderOfATicketMustBeGone() {
        var first = fx.ticket("A");
        var second = fx.ticket("A");
        var both = new UnloadTicket(new PluginId("A"), "1.0", fx.root,
            List.of(first.loaders().getFirst(), second.loaders().getFirst()), List.of(), List.of());
        fx.tracker.track(both);
        first.loaders().getFirst().clear();
        assertEquals(Verdict.WAITING, fx.tracker.entries().getFirst().verdict());
        second.loaders().getFirst().clear();
        assertEquals(Verdict.COLLECTED, fx.tracker.entries().getFirst().verdict());
    }

    @Test
    void onDemandProbesRunBothKindsAndAtMostOncePerThirtySeconds() {
        fx.platform.leakProbe().cheap("A", HOLDER).deep("A", DEEP);
        fx.tracker.track(fx.ticket("A"));
        var tasks = fx.platform.tasks();
        var first = fx.tracker.probeNow();
        tasks.runUntilIdle();
        assertTrue(first.isDone());
        assertEquals(List.of(HOLDER, DEEP), first.join().getFirst().holders());
        assertEquals(1, fx.calls("cheap").size());
        assertEquals(1, fx.calls("deep").size());
        assertEquals("deep A PT10S", fx.calls("deep").getFirst());
        fx.tracker.probeNow();
        tasks.advance(Duration.ofSeconds(25));
        assertEquals(1, fx.calls("cheap").size());
        assertEquals(1, fx.calls("deep").size());
        tasks.advance(Duration.ofSeconds(6));
        var later = fx.tracker.probeNow();
        tasks.runUntilIdle();
        assertTrue(later.isDone());
        assertEquals(2, fx.calls("cheap").size());
        assertEquals(2, fx.calls("deep").size());
    }

    @Test
    void collectedEntriesAreNotProbedAndLoseTheirHolders() {
        fx.platform.leakProbe().cheap("A", HOLDER);
        var ticket = fx.ticket("A");
        fx.tracker.track(ticket);
        fx.platform.tasks().advance(Duration.ofSeconds(10));
        assertEquals(List.of(HOLDER), fx.tracker.entries().getFirst().holders());
        fx.collect(ticket);
        assertEquals(List.of(), fx.tracker.entries().getFirst().holders());
        fx.tracker.probeNow();
        fx.platform.tasks().runUntilIdle();
        assertEquals(1, fx.calls("cheap").size());
    }

    @Test
    void theHistoryIsBoundedAndCollectedEntriesGoFirst() {
        var tickets = new ArrayList<UnloadTicket>();
        for (var i = 0; i < LeakTracker.MAX_ENTRIES; i++) {
            tickets.add(fx.ticket("P" + i));
            fx.tracker.track(tickets.getLast());
        }
        fx.collect(tickets.get(5));
        fx.tracker.track(fx.ticket("Extra"));
        var names = fx.tracker.entries().stream().map(e -> e.plugin().name()).toList();
        assertEquals(LeakTracker.MAX_ENTRIES, names.size());
        assertEquals("Extra", names.getFirst());
        assertFalse(names.contains("P5"));
        assertTrue(names.contains("P0"));
        fx.tracker.track(fx.ticket("Extra2"));
        assertFalse(fx.tracker.entries().stream().anyMatch(e -> e.plugin().name().equals("P0")));
        fx.platform.tasks().advance(Duration.ofHours(7));
    }

    @Test
    void anOperationWithSeveralTicketsSharesTwoCanaries() {
        fx.tracker.trackAll(List.of(fx.ticket("A"), fx.ticket("B"), fx.ticket("C")));
        assertEquals(1, fx.canaries.calls);
        fx.canaries.collect(0, 2);
        assertTrue(fx.tracker.entries().stream().allMatch(e -> e.verdict() == Verdict.SUSPECT));
        fx.tracker.track(fx.ticket("D"));
        assertEquals(2, fx.canaries.calls);
        assertEquals(Verdict.WAITING, fx.tracker.entries().getFirst().verdict());
    }

    @Test
    void theVersionIsTheOneOfTheTicketUnlessGiven() {
        fx.tracker.track(fx.ticket("A"));
        fx.tracker.track(fx.ticket("B"), "2.5");
        var entries = fx.tracker.entries();
        assertEquals("2.5", entries.get(0).version());
        assertEquals("1.0", entries.get(1).version());
    }

    @Test
    void closeCancelsEveryScheduledCheckAndForgetsTheEntries() {
        fx.platform.leakProbe().cheap("A", HOLDER);
        fx.tracker.track(fx.ticket("A"));
        fx.tracker.close();
        fx.platform.tasks().advance(Duration.ofHours(7));
        assertEquals(List.of(), fx.platform.log().lines("cheap", "deep"));
        assertEquals(List.of(), fx.tracker.entries());
        fx.tracker.track(fx.ticket("B"));
        assertEquals(List.of(), fx.tracker.entries());
        assertTrue(fx.tracker.probeNow().join().isEmpty());
        fx.tracker.close();
    }

    @Test
    void aProbeThatFailsIsRecordedInTheEntryAndDoesNotStopTheTracker() {
        var failing = new LeakProbe() {
            @Override
            public List<Holder> cheap(UnloadTicket t) {
                throw new IllegalStateException("walk failed");
            }

            @Override
            public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
                return CompletableFuture.failedFuture(new java.io.UncheckedIOException(new java.io.IOException("x")));
            }
        };
        var tracker = new LeakTracker(fx.platform.tasks(), failing, fx.canaries, fx.platform.clock());
        tracker.track(fx.ticket("A"));
        fx.platform.tasks().advance(Duration.ofSeconds(10));
        assertEquals("java.lang.IllegalStateException", tracker.entries().getFirst().probeFailure().orElseThrow());
        fx.platform.tasks().advance(Duration.ofMinutes(5));
        assertEquals("java.lang.IllegalStateException, java.io.UncheckedIOException",
            tracker.entries().getFirst().probeFailure().orElseThrow());
        assertFalse(tracker.entries().getFirst().probed());
        assertEquals(Verdict.WAITING, tracker.entries().getFirst().verdict());
    }

    @Test
    void deepWalksRunOneAtATime() {
        var pending = new ArrayList<CompletableFuture<List<Holder>>>();
        var manual = new LeakProbe() {
            @Override
            public List<Holder> cheap(UnloadTicket t) {
                return List.of();
            }

            @Override
            public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
                var future = new CompletableFuture<List<Holder>>();
                pending.add(future);
                return future;
            }
        };
        var tracker = new LeakTracker(fx.platform.tasks(), manual, fx.canaries, fx.platform.clock());
        tracker.track(fx.ticket("A"));
        tracker.track(fx.ticket("B"));
        tracker.track(fx.ticket("C"));
        var done = tracker.probeNow();
        fx.platform.tasks().runUntilIdle();
        assertEquals(1, pending.size());
        pending.get(0).complete(List.of(HOLDER));
        fx.platform.tasks().runUntilIdle();
        assertEquals(2, pending.size());
        pending.get(1).complete(List.of(DEEP));
        fx.platform.tasks().runUntilIdle();
        pending.get(2).complete(List.of());
        assertTrue(done.isDone());
        assertEquals(3, pending.size());
        assertTrue(tracker.entries().stream().allMatch(LeakEntry::probed));
    }
}
