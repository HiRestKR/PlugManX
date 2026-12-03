package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Time, object and element limits, cancelling, the share of one core, and the objects the server holds for a moment. */
class GraphWalkLimitsTest {
    private final OwnedWorld world = new OwnedWorld();

    private static Graph.Node chain(int length) {
        var first = new Graph.Node();
        var node = first;
        for (var i = 1; i < length; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        return first;
    }

    private List<Holder> run(Object start, WalkSettings settings, java.util.function.BooleanSupplier cancelled) {
        return new GraphWalk(LoaderSet.of(world.ticket()), settings, cancelled, System::nanoTime)
            .run(List.of(new WalkRoot("plugin B", new Graph.Box(start), WalkRoot.UNLIMITED)));
    }

    @Test
    void theTimeLimitStopsTheWalkAndSaysSo() {
        var settings = new WalkSettings(5_000_000, Duration.ofMillis(100), 100_000, 5_000_000L, 5_000_000L, Set.of());
        var holders = run(chain(1_500_000), settings, () -> false);
        assertEquals(2, holders.size(), holders.toString());
        assertTrue(holders.getLast().detail().startsWith("stopped at the time limit after "), holders.getLast().detail());
        var checked = java.util.regex.Pattern.compile("after (\\d+) objects").matcher(holders.getLast().detail());
        assertTrue(checked.find() && Long.parseLong(checked.group(1)) < 1_500_000, "the walk was cut: " + holders.getLast().detail());
        assertEquals(false, holders.getLast().certain());
    }

    @Test
    void theObjectLimitStopsTheWalkAndSaysSo() {
        var settings = new WalkSettings(1000, Duration.ofSeconds(30), 100_000, 50_000_000L, 0L, Set.of());
        var holders = run(chain(100_000), settings, () -> false);
        assertTrue(holders.getLast().detail().startsWith("stopped at the object count limit after 1000 objects"), holders.getLast().detail());
    }

    @Test
    void cancellingStopsTheWalkBetweenChunksAndLeavesNothingToReport() throws Exception {
        var polls = new java.util.concurrent.atomic.AtomicInteger();
        var settings = new WalkSettings(5_000_000, Duration.ofSeconds(60), 100_000, 2_000_000L, 2_000_000L, Set.of());
        var start = chain(1_500_000);
        // cancelled at the twentieth look, which the walk takes after about six hundred objects of one and a half million
        var holders = run(start, settings, () -> polls.incrementAndGet() > 20);
        assertEquals(List.of(), holders, "a walk that was cancelled reports nothing");
    }

    @Test
    void theWalkRestsMostOfTheTime() {
        var start = chain(1_000_000);
        var free = new WalkSettings(2_000_000, Duration.ofMinutes(2), 100_000, 3_000_000L, 0L, Set.of());
        var paced = new WalkSettings(2_000_000, Duration.ofMinutes(2), 100_000, 3_000_000L, 12_000_000L, Set.of());
        var fastest = Long.MAX_VALUE;
        for (var round = 0; round < 2; round++) {
            var begin = System.nanoTime();
            run(start, free, () -> false);
            fastest = Math.min(fastest, System.nanoTime() - begin);
        }
        var begin = System.nanoTime();
        var holders = run(start, paced, () -> false);
        var slow = System.nanoTime() - begin;
        System.out.printf("WALK-DUTY objects=1000000 free=%d ms paced=%d ms%n", fastest / 1_000_000, slow / 1_000_000);
        assertTrue(holders.getFirst().detail().startsWith("holder not found, checked 1000001 objects"), holders.toString());
        // three milliseconds of work to twelve of rest is five times the time; a walk that does not rest is about as fast as the free one
        assertTrue(slow >= 2 * fastest, "it does not rest: " + slow / 1_000_000 + " ms against " + fastest / 1_000_000 + " ms");
    }

    @Test
    void aHugeMapIsReadUpToTheElementCapAndTheRestIsCountedAsSkipped() {
        var map = new HashMap<Integer, Object>();
        for (var i = 0; i < 50_000; i++) map.put(i, new Graph.Box());
        var settings = new WalkSettings(2_000_000, Duration.ofSeconds(30), 1000, 50_000_000L, 0L, Set.of());
        var holders = run(map, settings, () -> false);
        assertTrue(holders.getFirst().detail().contains("checked 1002 objects (skipped 1)"), holders.getFirst().detail());
    }

    @Test
    void aMapOfManyOldObjectsGivesOnePathAndDoesNotFillTheTable() {
        var map = new HashMap<Integer, Object>();
        for (var i = 0; i < 200_000; i++) map.put(i, world.make(Owned.Runner.class));
        var holders = run(map, GraphWalkTest.SETTINGS, () -> false);
        assertEquals(1, holders.size(), holders.toString());
        assertTrue(holders.getFirst().certain());
    }

    @Test
    void referencesTheServerHoldsOnlyForAMomentAreNotFollowedWhileTheUnloadIsYoung() {
        var scheduler = new Graph.Scheduler();
        scheduler.head = world.make(Owned.Runner.class);
        var young = GraphWalkTest.SETTINGS.withTransients(Set.of(Graph.Scheduler.class.getName() + "#head"));
        assertTrue(run(scheduler, young, () -> false).getFirst().detail().startsWith("holder not found"));
        var old = run(scheduler, GraphWalkTest.SETTINGS, () -> false);
        assertTrue(old.getFirst().detail().endsWith(Graph.Scheduler.class.getName() + ".head → " + Owned.Runner.class.getName()), old.toString());
        var other = new Graph.Scheduler();
        other.tail = world.make(Owned.Runner.class);
        assertTrue(run(other, young, () -> false).getFirst().certain());
    }

    @Test
    void severalRootsAreWalkedTogetherAndTheShortestPathWins() {
        var plugin = new Graph.Box(new Graph.Box(new Graph.Box(world.make(Owned.Runner.class))));
        var server = new Graph.Box(world.make(Owned.Runner.class));
        var roots = new ArrayList<WalkRoot>(List.of(new WalkRoot("plugin B", plugin, WalkRoot.UNLIMITED), new WalkRoot("CraftServer", server, 6)));
        var holders = new GraphWalk(LoaderSet.of(world.ticket()), GraphWalkTest.SETTINGS, () -> false, System::nanoTime).run(roots);
        assertEquals(2, holders.size(), holders.toString());
        assertEquals("plugin B", holders.getFirst().where(), "the plugin root is walked first");
        assertEquals("CraftServer", holders.getLast().where());
    }
}
