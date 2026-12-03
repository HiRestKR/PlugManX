package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.link.ClassCandidates;
import kr.hirest.plugman.paper.link.ClassIndex;
import kr.hirest.plugman.paper.testkit.ClassFactory;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The narrowed names give the same answers as all names, on a jar of thousands of classes whose classes are really loaded
 * by one loader; and what that saves the main thread, printed (the machine is shared, so nothing is asserted on time).
 */
class CandidateEqualityTest {
    private static final String EVENT = "org/bukkit/event/Event";
    private static final String PAPER_GOAL = "com/destroystokyo/paper/entity/ai/Goal";
    private static final String SERVER_GOAL = "net/minecraft/world/entity/ai/goal/Goal";
    private static final String OBJECT = "java/lang/Object";
    private static final PluginId ID = new PluginId("Target");

    @TempDir
    Path folder;

    private final List<HandlerList> made = new ArrayList<>();

    @AfterEach
    void forgetTheLists() {
        Internals.resolve().misc().handlerLists().removeAll(made);
    }

    /** Defines the classes of the map itself, as a plugin loader does. */
    private static final class Defining extends ClassLoader {
        private final Map<String, byte[]> bytes;

        Defining(Map<String, byte[]> bytes) {
            super(CandidateEqualityTest.class.getClassLoader());
            this.bytes = bytes;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            var found = bytes.get(name.replace('.', '/') + ".class");
            if (found == null) throw new ClassNotFoundException(name);
            return defineClass(name, found, 0, found.length);
        }

        Class<?> held(String name) {
            return findLoadedClass(name);
        }
    }

    /** Events with and without a list, goals three deep, classes that are neither, and plain ones for the rest. */
    private static Map<String, byte[]> fixture(int total, boolean goals, int events) {
        var out = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < events; i++) put(out, "ev/Own" + i, ClassFactory.withList("ev/Own" + i, EVENT));
        for (var i = 0; i < events / 2; i++) {
            put(out, "ev/Abs" + i, ClassFactory.withList("ev/Abs" + i, EVENT));
            put(out, "ev/Kid" + i, ClassFactory.plain("ev/Kid" + i, "ev/Abs" + i));
        }
        for (var i = 0; i < events * 2 / 5; i++) put(out, "ev/Bare" + i, ClassFactory.plain("ev/Bare" + i, EVENT));
        for (var i = 0; i < events / 5; i++) put(out, "ev/If" + i, ClassFactory.accessorOnly("ev/If" + i, OBJECT, true));
        for (var i = 0; i < events / 10; i++) put(out, "ev/Rec" + i, ClassFactory.accessorOnly("ev/Rec" + i, "java/lang/Record", false));
        for (var i = 0; i < events / 5; i++) put(out, "ev/Mode" + i, ClassFactory.plain("ev/Mode" + i, "java/lang/Enum"));
        for (var i = 0; goals && i < events * 2 / 5; i++) {
            put(out, "gl/A" + i, ClassFactory.plain("gl/A" + i, OBJECT, PAPER_GOAL));
            put(out, "gl/B" + i, ClassFactory.plain("gl/B" + i, "gl/A" + i));
            put(out, "gl/C" + i, ClassFactory.plain("gl/C" + i, "gl/B" + i));
        }
        for (var i = 0; goals && i < events / 5; i++) put(out, "gl/S" + i, ClassFactory.plain("gl/S" + i, SERVER_GOAL));
        for (var i = 0; i < total / 100; i++) put(out, "fill/List" + i, ClassFactory.plain("fill/List" + i, "java/util/ArrayList"));
        for (var i = 0; out.size() < total; i++) put(out, "fill/F" + i, ClassFactory.plain("fill/F" + i, OBJECT));
        return out;
    }

    private static void put(Map<String, byte[]> out, String name, byte[] bytes) {
        out.put(name + ".class", bytes);
    }

    private static List<String> dotted(Map<String, byte[]> classes) {
        return classes.keySet().stream().map(name -> name.substring(0, name.length() - ".class".length()).replace('/', '.')).toList();
    }

    private ClassCandidates.Found scan(Map<String, byte[]> classes) throws IOException {
        try (var jar = new JarFile(ClassFactory.jar(folder.resolve("t" + classes.size() + ".jar"), classes).toFile())) {
            return ClassCandidates.scan(jar, GoalCleaner.serverClasses());
        }
    }

    private Defining define(Map<String, byte[]> classes) throws ClassNotFoundException {
        var loader = new Defining(classes);
        for (var name : dotted(classes)) loader.loadClass(name);
        return loader;
    }

    private ArrayList<HandlerList> listsOf(Defining loader, List<String> names) throws ReflectiveOperationException {
        var table = new ArrayList<HandlerList>();
        for (var name : names) {
            var type = loader.held(name);
            if (type == null || !Event.class.isAssignableFrom(type)) continue;
            try {
                var list = (HandlerList) type.getDeclaredMethod("getHandlerList").invoke(null);
                table.add(list);
                made.add(list);
            } catch (NoSuchMethodException none) {
                continue;
            }
        }
        return table;
    }

    private record Removed(int counted, Set<HandlerList> left, int asked) {
    }

    private Removed removeEvents(Defining loader, TargetRef target, List<HandlerList> lists, List<String> names) {
        var asked = new AtomicInteger();
        var foreign = new HandlerList();
        made.add(foreign);
        var table = new ArrayList<HandlerList>(lists);
        table.add(foreign);
        var cleaner = new HandlerListCleaner(() -> table, l -> true, (l, name) -> {
            asked.incrementAndGet();
            return loader.held(name);
        }, () -> names);
        var report = new Cleaner(List.of(cleaner.collect(), cleaner.remove()), reason -> "").run(target);
        assertEquals(List.of(), report.failures());
        var left = Collections.newSetFromMap(new IdentityHashMap<HandlerList, Boolean>());
        left.addAll(table);
        return new Removed(report.counts().isEmpty() ? 0 : report.counts().getFirst().count(), left, asked.get());
    }

    private static boolean goalDecision(Defining loader, TargetRef target, List<String> names, AtomicInteger asked) {
        var loaded = new LoadedClasses() {
            @Override
            public boolean canAsk(ClassLoader any) {
                return true;
            }

            @Override
            public Class<?> find(ClassLoader any, String name) {
                asked.incrementAndGet();
                return loader.held(name);
            }
        };
        return GoalCleaner.loadedGoalClass(() -> names, loaded).test(target);
    }

    @Test
    void theSameListsAreRemovedAndTheSameGoalDecisionIsMadeWithTheNarrowedNames() throws Exception {
        var classes = fixture(2000, true, 100);
        assertEquals(2000, classes.size());
        var found = scan(classes);
        var loader = define(classes);
        var target = new TargetRef(FakePlugins.meta("Target"), null, List.of(loader));
        var all = dotted(classes);
        var lists = listsOf(loader, all);
        assertEquals(150, lists.size(), "100 own and 50 abstract parents keep a list");

        var every = removeEvents(loader, target, lists, all);
        var narrowed = removeEvents(loader, target, lists, found.events());
        assertEquals(150, every.counted());
        assertEquals(every.counted(), narrowed.counted());
        assertEquals(1, every.left().size(), "only the list of another loader stays");
        assertEquals(1, narrowed.left().size());
        assertEquals(2000, every.asked());
        assertTrue(narrowed.asked() <= 200, "asked " + narrowed.asked());

        var askedAll = new AtomicInteger();
        var askedNarrow = new AtomicInteger();
        assertTrue(goalDecision(loader, target, all, askedAll));
        assertTrue(goalDecision(loader, target, found.goals(), askedNarrow));
        assertTrue(found.goals().size() <= 300, "goals " + found.goals().size());
        var goalNames = new HashSet<>(found.goals());
        for (var name : all) {
            var type = loader.held(name);
            var goal = type != null && (net.minecraft.world.entity.ai.goal.Goal.class.isAssignableFrom(type)
                || com.destroystokyo.paper.entity.ai.Goal.class.isAssignableFrom(type));
            assertFalse(goal && !goalNames.contains(name), name + " is a goal that the narrowed names miss");
        }
    }

    @Test
    void aJarWithoutGoalsIsSkippedWithEitherListOfNames() throws Exception {
        var classes = fixture(2000, false, 100);
        var found = scan(classes);
        var loader = define(classes);
        var target = new TargetRef(FakePlugins.meta("Target"), null, List.of(loader));
        assertFalse(goalDecision(loader, target, dotted(classes), new AtomicInteger()));
        assertFalse(goalDecision(loader, target, found.goals(), new AtomicInteger()));
        assertEquals(List.of(), found.goals());
    }

    @Test
    void theMainThreadAsksAboutFewNamesNotAboutEveryClass() throws Exception {
        var classes = fixture(5000, true, 20);
        var found = scan(classes);
        var loader = define(classes);
        var target = new TargetRef(FakePlugins.meta("Target"), null, List.of(loader));
        var everyName = new ClassIndex();
        var events = new ClassIndex();
        var goals = new ClassIndex();
        publish(everyName, dotted(classes));
        publish(events, found.events());
        publish(goals, found.goals());
        listsOf(loader, dotted(classes));

        var eventsBefore = time(() -> collect(loader, target, everyName));
        var eventsAfter = time(() -> collect(loader, target, events));
        var goalsBefore = time(() -> goalDecision(loader, target, names(everyName), new AtomicInteger()));
        var goalsAfter = time(() -> goalDecision(loader, target, names(goals), new AtomicInteger()));
        System.out.printf("[l2-perf] 5000 candidate names, main-thread cost in ms (first call / median of 21):%n"
                + "[l2-perf] event-classes before %.3f / %.3f, after %.3f / %.3f (%d names)%n"
                + "[l2-perf] mob-goals     before %.3f / %.3f, after %.3f / %.3f (%d names)%n",
            eventsBefore[0], eventsBefore[1], eventsAfter[0], eventsAfter[1], found.events().size(),
            goalsBefore[0], goalsBefore[1], goalsAfter[0], goalsAfter[1], found.goals().size());
    }

    private static void publish(ClassIndex index, List<String> names) {
        var capture = index.begin(ID);
        index.capture(capture, List.of(sink -> names.forEach(name -> sink.accept(name.replace('.', '/') + ".class"))));
    }

    private static List<String> names(ClassIndex index) {
        var out = new ArrayList<String>();
        index.names(ID).orElseThrow().forEach(out::add);
        return out;
    }

    private static void collect(Defining loader, TargetRef target, ClassIndex index) {
        var cleaner = new HandlerListCleaner(ArrayList::new, l -> true, (l, name) -> loader.held(name), () -> names(index));
        new Cleaner(List.of(cleaner.collect()), reason -> "").run(target);
    }

    /** The first call and the median of 21 more, in milliseconds. */
    private static double[] time(Runnable work) {
        var first = nanos(work);
        var runs = new double[21];
        for (var i = 0; i < runs.length; i++) runs[i] = nanos(work);
        Arrays.sort(runs);
        return new double[]{first, runs[runs.length / 2]};
    }

    private static double nanos(Runnable work) {
        var start = System.nanoTime();
        work.run();
        return (System.nanoTime() - start) / 1_000_000.0;
    }
}
