package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.link.ClassCandidates;
import kr.hirest.plugman.paper.link.ClassIndex;
import kr.hirest.plugman.paper.testkit.ClassFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the cleaners are given: the small sets when they are known in full, all names otherwise, nothing after the unload. */
class CandidateIndexTest {
    private static final PluginId ID = new PluginId("A");
    @TempDir
    Path folder;

    private final List<Runnable> async = new ArrayList<>();
    private boolean refuse;
    private final Tasks tasks = new Tasks() {
        @Override
        public void main(Runnable r) {
            throw new AssertionError();
        }

        @Override
        public void async(Runnable r) {
            if (refuse) throw new IllegalStateException("disabled");
            async.add(r);
        }

        @Override
        public void asyncLater(Duration d, Runnable r) {
            throw new AssertionError();
        }

        @Override
        public boolean onMain() {
            return true;
        }
    };

    private JarFile jar() throws IOException {
        var classes = new LinkedHashMap<String, byte[]>();
        classes.put("a/Event.class", ClassFactory.withList("a/Event", "org/bukkit/event/Event"));
        classes.put("a/Goal.class", ClassFactory.plain("a/Goal", "java/lang/Object", "com/destroystokyo/paper/entity/ai/Goal"));
        classes.put("a/Plain.class", ClassFactory.plain("a/Plain", "java/lang/Object"));
        return new JarFile(ClassFactory.jar(folder.resolve("a.jar"), classes).toFile());
    }

    private static List<String> list(java.util.Collection<String> names) {
        return List.copyOf(names);
    }

    @Test
    void theSmallSetsAreGivenOnceTheyAreKnownInFullAndTheWholeListBefore() throws Exception {
        var indexes = new NameIndexes(new ClassIndex(), tasks, name -> ClassCandidates.Verdict.NOT_GOAL);
        try (var jar = jar()) {
            indexes.loaded(ID, jar, List.of("a.Event", "a.Goal", "a.Plain"), List.of(getClass().getClassLoader()));
            assertEquals(List.of(), list(indexes.events(ID)), "nothing is known yet, as before");
            async.removeFirst().run();
            assertEquals(List.of("a.Event"), list(indexes.events(ID)));
            assertEquals(List.of("a.Goal"), list(indexes.goals(ID)));
            assertEquals(List.of("a.Event", "a.Goal", "a.Plain"), list(indexes.names(ID)));
        }
    }

    @Test
    void aJarThatCannotBeReadLeavesTheOldAnswerOfAllNames() throws Exception {
        var indexes = new NameIndexes(new ClassIndex(), tasks);
        indexes.loaded(ID, null, List.of("a.Event", "a.Plain"), List.of(getClass().getClassLoader()));
        async.removeFirst().run();
        assertEquals(List.of("a.Event", "a.Plain"), list(indexes.events(ID)));
        assertEquals(List.of("a.Event", "a.Plain"), list(indexes.goals(ID)));
        var closed = jar();
        closed.close();
        indexes.loaded(ID, closed, List.of("a.Plain"), List.of(getClass().getClassLoader()));
        async.removeFirst().run();
        assertEquals(List.of("a.Plain"), list(indexes.events(ID)), "a jar that was closed meanwhile is not a jar without events");
    }

    @Test
    void aRunningPluginIsReadFromTheJarItsLoaderHasOpen() throws Exception {
        var indexes = new NameIndexes(new ClassIndex(), tasks);
        try (var jar = jar()) {
            indexes.running(ID, jar, List.of(getClass().getClassLoader()));
            async.removeFirst().run();
            assertEquals(List.of("a.Event"), list(indexes.events(ID)));
        }
    }

    @Test
    void nothingIsHeldAfterTheUnloadAndAnOldCaptureBringsNothingBack() throws Exception {
        var indexes = new NameIndexes(new ClassIndex(), tasks);
        try (var jar = jar()) {
            indexes.loaded(ID, jar, List.of("a.Event", "a.Goal", "a.Plain"), List.of(getClass().getClassLoader()));
            async.removeFirst().run();
            indexes.dropped(ID);
            assertEquals(List.of(), list(indexes.events(ID)));
            assertEquals(List.of(), list(indexes.goals(ID)));
            indexes.loaded(ID, jar, List.of("a.Event"), List.of(getClass().getClassLoader()));
            indexes.dropped(ID);
            async.removeFirst().run();
            assertEquals(List.of(), list(indexes.events(ID)), "a capture of a version that is gone publishes nothing");
            assertEquals(List.of(), list(indexes.goals(ID)));
        }
    }

    @Test
    void aRefusedCaptureEndsAndTheOutsideQuestionReachesTheScan() throws Exception {
        var asked = new ArrayList<String>();
        var indexes = new NameIndexes(new ClassIndex(), tasks, name -> {
            asked.add(name);
            return ClassCandidates.Verdict.NOT_GOAL;
        });
        var classes = new LinkedHashMap<String, byte[]>();
        classes.put("a/L.class", ClassFactory.plain("a/L", "lib/Base"));
        try (var jar = new JarFile(ClassFactory.jar(folder.resolve("b.jar"), classes).toFile())) {
            indexes.loaded(ID, jar, List.of("a.L"), List.of(getClass().getClassLoader()));
            async.removeFirst().run();
            assertEquals(List.of("lib/Base"), asked);
            assertEquals(List.of(), list(indexes.goals(ID)), "complete and empty: nothing to ask the loaders about");
            refuse = true;
            indexes.loaded(ID, jar, List.of("a.L"), List.of(getClass().getClassLoader()));
            assertEquals(List.of(), list(indexes.goals(ID)), "abandoned: the answer is the unknown list");
        }
    }
}
