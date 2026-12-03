package kr.hirest.plugman.paper.leak;

import kr.hirest.plugman.core.platform.Holder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the graph walk follows and what it does not. */
class GraphWalkTest {
    static final WalkSettings SETTINGS = new WalkSettings(2_000_000, Duration.ofSeconds(30), 100_000, 50_000_000L, 0L, Set.of());
    static final String BOX = Graph.Box.class.getName();
    static final String RUNNER = Owned.Runner.class.getName();
    private final OwnedWorld world = new OwnedWorld();

    Object target() {
        return world.make(Owned.Runner.class);
    }

    List<Holder> walk(Object start) {
        return walk(start, SETTINGS);
    }

    List<Holder> walk(Object start, WalkSettings settings) {
        return new GraphWalk(LoaderSet.of(world.ticket()), settings, () -> false, System::nanoTime)
            .run(List.of(new WalkRoot("plugin B", start, WalkRoot.UNLIMITED)));
    }

    /** The one path found, as {@code where: detail}. */
    String path(Object start) {
        var holders = walk(start);
        assertEquals(1, holders.size(), holders.toString());
        assertTrue(holders.getFirst().certain());
        return holders.getFirst().where() + ": " + holders.getFirst().detail();
    }

    static Arguments in(String name, Function<Object, Object> make, String edge) {
        return Arguments.of(name, make, edge);
    }

    static Stream<Arguments> containers() {
        Comparator<Object> byIdentity = Comparator.comparingInt(System::identityHashCode);
        return Stream.of(
            in("ArrayList", t -> new ArrayList<>(List.of(t)), "ArrayList element"),
            in("LinkedList", t -> new LinkedList<>(List.of(t)), "LinkedList element"),
            in("ArrayDeque", t -> new ArrayDeque<>(List.of(t)), "ArrayDeque element"),
            in("PriorityQueue", t -> {
                var queue = new PriorityQueue<>(byIdentity);
                queue.add(t);
                return queue;
            }, "PriorityQueue element"),
            in("HashSet", t -> new HashSet<>(List.of(t)), "HashSet element"),
            in("LinkedHashSet", t -> new LinkedHashSet<>(List.of(t)), "LinkedHashSet element"),
            in("TreeSet", t -> {
                var set = new TreeSet<>(byIdentity);
                set.add(t);
                return set;
            }, "TreeSet element"),
            in("HashMap value", t -> new HashMap<>(Map.of("k", t)), "HashMap value"),
            in("HashMap key", t -> new HashMap<>(Map.of(t, "v")), "HashMap key"),
            in("LinkedHashMap", t -> new LinkedHashMap<>(Map.of("k", t)), "LinkedHashMap value"),
            in("TreeMap", t -> new TreeMap<>(Map.of("k", t)), "TreeMap value"),
            in("ConcurrentHashMap", t -> new ConcurrentHashMap<>(Map.of("k", t)), "ConcurrentHashMap value"),
            in("KeySetView", t -> {
                var set = ConcurrentHashMap.newKeySet();
                set.add(t);
                return set;
            }, "KeySetView element"),
            in("ConcurrentSkipListMap", t -> new ConcurrentSkipListMap<>(Map.of("k", t)), "ConcurrentSkipListMap value"),
            in("CopyOnWriteArrayList", t -> new CopyOnWriteArrayList<>(List.of(t)), "CopyOnWriteArrayList element"),
            in("CopyOnWriteArraySet", t -> new CopyOnWriteArraySet<>(List.of(t)), "CopyOnWriteArraySet element"),
            in("ConcurrentLinkedQueue", t -> new ConcurrentLinkedQueue<>(List.of(t)), "ConcurrentLinkedQueue element"),
            in("ConcurrentLinkedDeque", t -> new ConcurrentLinkedDeque<>(List.of(t)), "ConcurrentLinkedDeque element"),
            in("IdentityHashMap", t -> {
                var map = new IdentityHashMap<Object, Object>();
                map.put("k", t);
                return map;
            }, "IdentityHashMap value"),
            in("EnumMap", t -> {
                var map = new EnumMap<Graph.Mode, Object>(Graph.Mode.class);
                map.put(Graph.Mode.A, t);
                return map;
            }, "EnumMap value"),
            in("Optional", Optional::of, "Optional value"),
            in("AtomicReference", AtomicReference::new, "AtomicReference value"),
            in("List.of", List::of, "List12 element"),
            in("Arrays.asList", Arrays::asList, "ArrayList element"),
            in("Collections.singletonList", Collections::singletonList, "SingletonList element"),
            in("array", t -> new Object[]{t}, "array element"),
            in("nested array", t -> new Object[][]{{t}}, "array element → array element"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("containers")
    void aTargetInsideEachListedContainerIsFoundWithItsPath(String name, Function<Object, Object> make, String edge) {
        var root = new Graph.Box(make.apply(target()));
        assertEquals("plugin B: " + BOX + ".value → " + edge + " → " + RUNNER, path(root));
    }

    @Test
    void privateFieldsAndFieldsOfSuperclassesAreFollowed() {
        var child = new Graph.Child();
        child.hide(target());
        assertEquals("plugin B: " + BOX + ".value → " + Graph.Parent.class.getName() + ".hidden → " + RUNNER, path(new Graph.Box(child)));
        var other = new Graph.Child();
        other.own(target());
        assertEquals("plugin B: " + BOX + ".value → " + Graph.Child.class.getName() + ".own → " + RUNNER, path(new Graph.Box(other)));
    }

    @Test
    void cyclesAreWalkedOnceAndEachObjectIsCounted() {
        var first = new Graph.Node();
        var node = first;
        for (var i = 0; i < 1000; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        node.next = first;
        var holders = walk(new Graph.Box(first));
        assertEquals(1, holders.size());
        assertFalse(holders.getFirst().certain());
        assertTrue(holders.getFirst().detail().startsWith("holder not found, checked 1002 objects (skipped 0)"), holders.getFirst().detail());
    }

    @Test
    void aVeryDeepChainNeedsNoRecursionAndItsPathIsShortened() {
        var first = new Graph.Node();
        var node = first;
        for (var i = 0; i < 50_000; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        node.payload = target();
        var path = path(new Graph.Box(first));
        assertTrue(path.contains("... 49"), path);
        assertTrue(path.endsWith(Graph.Node.class.getName() + ".payload → " + RUNNER), path);
        assertTrue(path.length() < 1500, "path length " + path.length());
    }

    @Test
    void theShortestPathWinsWhenThereAreTwo() {
        var target = target();
        var longWay = new Graph.Node();
        longWay.next = new Graph.Node();
        longWay.next.payload = target;
        var root = new Graph.Box(longWay);
        root.other = target;
        assertEquals("plugin B: " + BOX + ".other → " + RUNNER, path(root));
    }

    @Test
    void atMostFiveDistinctPathsAreReported() {
        var root = new Graph.Box();
        var all = new Object[8];
        for (var i = 0; i < 8; i++) {
            Object nested = target();
            for (var depth = 0; depth <= i; depth++) nested = new Object[]{nested};
            all[i] = nested;
        }
        root.value = all;
        var holders = walk(root);
        assertEquals(GraphWalk.MAX_PATHS, holders.size(), holders.toString());
        assertEquals(5, holders.stream().map(Holder::detail).distinct().count());
    }

    @Test
    void anObjectHeldOnlyByWeakOrSoftReferencesIsNotFound() {
        var root = new Graph.Box(new Object[]{new WeakReference<>(target()), new SoftReference<>(target())});
        var holders = walk(root);
        assertEquals(1, holders.size());
        assertTrue(holders.getFirst().detail().startsWith("holder not found"));
        var strong = new Graph.StrongWeak(new Object());
        strong.extra = target();
        assertEquals("plugin B: " + BOX + ".value → " + Graph.StrongWeak.class.getName() + ".extra → " + RUNNER, path(new Graph.Box(strong)));
    }

    @Test
    void enumsRecordsLambdasAndInnerClassesAreFollowed() {
        var target = target();
        Graph.Mode.A.extra = target;
        try {
            assertEquals("plugin B: " + BOX + ".value → " + Graph.Mode.class.getName() + ".extra → " + RUNNER, path(new Graph.Box(Graph.Mode.A)));
        } finally {
            Graph.Mode.A.extra = null;
        }
        assertEquals("plugin B: " + BOX + ".value → " + Graph.Rec.class.getName() + ".b → " + RUNNER, path(new Graph.Box(new Graph.Rec(1, target))));
        Runnable captured = () -> target.hashCode();
        var lambda = path(new Graph.Box(captured));
        assertTrue(lambda.contains("arg$1 → " + RUNNER), lambda);
        var outer = new Graph.Outer();
        outer.held = target;
        var inner = path(new Graph.Box(outer.inner()));
        assertTrue(inner.contains("this$0 → " + Graph.Outer.class.getName() + ".held → " + RUNNER), inner);
    }

    @Test
    void aClassOrALoaderHeldStronglyIsAHit() throws ClassNotFoundException {
        var type = world.loader.loadClass(RUNNER);
        assertEquals("plugin B: " + BOX + ".value → " + type.getName() + " (class)", path(new Graph.Box(type)));
        assertEquals("plugin B: " + BOX + ".value → HashMap value → " + type.getName() + " (class)", path(new Graph.Box(new HashMap<>(Map.of("k", type)))));
        assertEquals("plugin B: " + BOX + ".value → the old plugin's class loader", path(new Graph.Box(world.loader)));
    }

    @Test
    void anObjectAtTheDepthLimitOfAServerRootIsStillWalkedForAnUnlimitedRoot() {
        var shared = new Graph.Box(target());
        var server = new Graph.Box(new Graph.Box(shared));
        var plugin = new Graph.Box(new Graph.Box(new Graph.Box(new Graph.Box(shared))));
        var roots = List.of(new WalkRoot("CraftServer", server, 2), new WalkRoot("plugin B", plugin, WalkRoot.UNLIMITED));
        var holders = new GraphWalk(LoaderSet.of(world.ticket()), SETTINGS, () -> false, System::nanoTime).run(roots);
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("plugin B", holders.getFirst().where());
        assertTrue(holders.getFirst().detail().endsWith(BOX + ".value → " + RUNNER), holders.getFirst().detail());
        var reversed = List.of(roots.get(1), roots.get(0));
        assertEquals(holders, new GraphWalk(LoaderSet.of(world.ticket()), SETTINGS, () -> false, System::nanoTime).run(reversed));
    }

    @Test
    void thePluginRootsAreWalkedToTheEndBeforeTheServerRootsGetWhatIsLeft() {
        var chain = new Graph.Node();
        var node = chain;
        for (var i = 0; i < 3000; i++) {
            node.next = new Graph.Node();
            node = node.next;
        }
        node.payload = target();
        var wide = new Object[100_000];
        for (var i = 0; i < wide.length; i++) wide[i] = new Graph.Box();
        var roots = List.of(new WalkRoot("CraftServer", new Graph.Box(wide), 6), new WalkRoot("plugin B", chain, WalkRoot.UNLIMITED));
        var settings = new WalkSettings(20_000, Duration.ofSeconds(30), 200_000, 50_000_000L, 0L, Set.of());
        var holders = new GraphWalk(LoaderSet.of(world.ticket()), settings, () -> false, System::nanoTime).run(roots);
        assertEquals("plugin B", holders.getFirst().where(), holders.toString());
        assertTrue(holders.getFirst().certain());
        assertTrue(holders.getLast().detail().startsWith("stopped at the object count limit"), holders.toString());
    }

    @Test
    void theStaticFieldsOfAPluginClassAreReachedThroughAnInstanceThatIsAStart() throws Exception {
        var loader = new Links.PluginLoader(Links.classes(), "-", ClassLoader.getPlatformClassLoader());
        var type = loader.loadClass(Links.D.class.getName());
        type.getField("cache").set(null, target());
        var instance = type.getDeclaredConstructor().newInstance();
        var guard = new FieldGuard(FieldGuard.NOTHING, ClassLoader.getPlatformClassLoader());
        var holders = new GraphWalk(LoaderSet.of(world.ticket()), SETTINGS, () -> false, System::nanoTime, guard)
            .run(List.of(new WalkRoot("plugin Other", instance, WalkRoot.UNLIMITED)));
        assertEquals(1, holders.size(), holders.toString());
        assertEquals("plugin Other: static " + Links.D.class.getName() + ".cache \u2192 " + RUNNER, holders.getFirst().where() + ": " + holders.getFirst().detail());
        assertTrue(holders.getFirst().certain());
    }

    @Test
    void aRootThatIsItselfOfTheOldPluginIsReportedWithoutAPath() {
        assertEquals("plugin B: " + RUNNER, path(target()));
    }

    @Test
    void staticFieldsAreReadOnlyForClassesOfWhichAnInstanceWasReached() {
        Graph.Registry.cache = target();
        Graph.Hidden.cache = target();
        try {
            var found = path(new Graph.Box(new Graph.Registry()));
            assertEquals("plugin B: " + BOX + ".value → static " + Graph.Registry.class.getName() + ".cache → " + RUNNER, found);
            assertTrue(walk(new Graph.Box(new Object[]{Graph.Hidden.class})).getFirst().detail().startsWith("holder not found"));
        } finally {
            Graph.Registry.cache = null;
            Graph.Hidden.cache = null;
        }
    }

    @Test
    void aClassWithAFailingStaticInitialiserIsNeverInitialised() {
        Graph.Flags.BOMB.set(false);
        var root = new Graph.Box(new Object[]{Graph.Bomb.class, new Graph.Bomb[0], new HashMap<>(Map.of("c", Graph.Bomb.class))});
        var holders = walk(root);
        assertTrue(holders.getFirst().detail().startsWith("holder not found"), holders.toString());
        assertFalse(Graph.Flags.BOMB.get(), "the walk initialised a class");
    }

    @Test
    void aSubclassOfAJdkCollectionIsNeverAskedButItsOwnFieldsAreRead() {
        Graph.Flags.HOSTILE_CALLS.set(0);
        var hostile = new Graph.HostileList();
        var cache = new Graph.Cache();
        cache.extra = target();
        var holders = walk(new Graph.Box(new Object[]{hostile, cache}));
        assertEquals(0, Graph.Flags.HOSTILE_CALLS.get(), "a plugin collection was asked");
        assertEquals(1, holders.size(), holders.toString());
        assertTrue(holders.getFirst().detail().contains(Graph.Cache.class.getName() + ".extra"), holders.getFirst().detail());
    }

    @Test
    void aWrappedOrLockedJdkCollectionIsSkippedWithoutWaitingForItsLock() throws Exception {
        var locked = Collections.synchronizedList(new ArrayList<Object>(List.of(target())));
        var holding = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var holder = new Thread(() -> {
            synchronized (locked) {
                holding.countDown();
                try {
                    release.await();
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        holding.await();
        try {
            var root = new Graph.Box(new Object[]{locked, new java.util.WeakHashMap<>(Map.of("k", "v")), new java.util.Vector<>(List.of(1))});
            var holders = walk(root);
            assertEquals(1, holders.size());
            assertTrue(holders.getFirst().detail().contains("(skipped 3)"), holders.getFirst().detail());
        } finally {
            release.countDown();
            holder.join();
        }
    }

    @Test
    void aCollectionThatChangesWhileItIsReadIsSkippedAndNothingIsThrown() {
        var list = new ArrayList<Object>(List.of("a", "b", "c"));
        var seen = new int[1];
        var outcome = Containers.expand(list, new Containers.Sink() {
            @Override
            public int label(HolderText text, Object arg) {
                return 0;
            }

            @Override
            public boolean take(Object child, int label) {
                if (seen[0]++ == 0) list.add("d");
                return true;
            }
        }, 100);
        assertEquals(Containers.Outcome.MODIFIED, outcome);
        assertEquals(1, seen[0]);
    }

    @Test
    void theDepthLimitOfARootIsKept() {
        var deep = new Graph.Box(new Graph.Box(new Graph.Box(target())));
        var shallow = new GraphWalk(LoaderSet.of(world.ticket()), SETTINGS, () -> false, System::nanoTime).run(List.of(new WalkRoot("CraftServer", deep, 2)));
        assertTrue(shallow.getFirst().detail().startsWith("holder not found"), shallow.toString());
        var enough = new GraphWalk(LoaderSet.of(world.ticket()), SETTINGS, () -> false, System::nanoTime).run(List.of(new WalkRoot("CraftServer", deep, 3)));
        assertEquals("CraftServer", enough.getFirst().where());
    }

    @Test
    void theNotFoundTextNamesWhatTheWalkCannotSee() {
        var detail = walk(new Graph.Box()).getFirst().detail();
        assertTrue(detail.contains("thread locals, virtual threads, JDBC drivers, JDK internal caches, static fields of classes without a reached instance"), detail);
        var local = new ThreadLocal<Object>();
        local.set(target());
        assertTrue(walk(new Graph.Box(local)).getFirst().detail().startsWith("holder not found"));
        local.remove();
    }
}
