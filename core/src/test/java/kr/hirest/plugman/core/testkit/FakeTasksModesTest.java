package kr.hirest.plugman.core.testkit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The modes of {@link FakeTasks} that stand for a plugin being disabled, and the hand-over of async work.
 */
class FakeTasksModesTest {
    @TempDir
    Path root;

    @Test
    void cancelQueuedDropsWhatWaitsAndRejectingRefusesWhatComes() {
        var tasks = FakePlatform.server(root).tasks();
        var ran = new ArrayList<String>();
        tasks.main(() -> ran.add("main"));
        tasks.async(() -> ran.add("async"));
        tasks.asyncLater(Duration.ofSeconds(1), () -> ran.add("later"));
        assertEquals(3, tasks.cancelQueued());
        tasks.advance(Duration.ofSeconds(2));
        assertEquals(List.of(), ran);
        tasks.rejecting(true);
        assertThrows(IllegalStateException.class, () -> tasks.main(() -> ran.add("main")));
        assertThrows(IllegalStateException.class, () -> tasks.async(() -> ran.add("async")));
        assertThrows(IllegalStateException.class, () -> tasks.asyncLater(Duration.ZERO, () -> ran.add("later")));
        tasks.rejecting(false).main(() -> ran.add("again"));
        tasks.runUntilIdle();
        assertEquals(List.of("again"), ran);
    }

    @Test
    void disableDoesBoth() {
        var tasks = FakePlatform.server(root).tasks();
        tasks.main(() -> {
            throw new AssertionError("a cancelled task ran");
        });
        tasks.disable();
        assertEquals(0, tasks.mainQueued());
        assertThrows(IllegalStateException.class, () -> tasks.main(() -> {
        }));
    }

    @Test
    void asMainIsTheMainThreadWithoutATick() throws Exception {
        var tasks = FakePlatform.server(root).tasks();
        var ran = new ArrayList<String>();
        tasks.main(() -> ran.add("queued"));
        var before = tasks.tickNumber();
        assertFalse(tasks.onMain());
        assertTrue(tasks.asMain(tasks::onMain));
        assertFalse(tasks.onMain());
        assertEquals(before, tasks.tickNumber());
        assertEquals(List.of(), ran);
    }

    @Test
    void asyncOnHandsAsyncTasksToTheExecutorAtOnce() {
        var tasks = FakePlatform.server(root).tasks();
        var handed = new ArrayList<Runnable>();
        var ran = new ArrayList<String>();
        tasks.asyncOn(handed::add);
        tasks.async(() -> ran.add("a"));
        tasks.runAsync();
        assertEquals(List.of(), ran);
        handed.removeFirst().run();
        assertEquals(List.of("a"), ran);
        tasks.asyncOn(null).async(() -> ran.add("b"));
        tasks.runAsync();
        assertEquals(List.of("a", "b"), ran);
    }
}
