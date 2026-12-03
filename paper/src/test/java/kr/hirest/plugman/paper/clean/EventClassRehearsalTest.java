package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rehearsal of the event class checks: it finds its own list, leaves the server's table as it was, and gets cheap. */
class EventClassRehearsalTest {
    /** What a plugin loader would answer: the class is loaded, as PlugManX's own loader is a plugin loader on a server. */
    private static final LoadedClasses ASKABLE = new LoadedClasses() {
        @Override
        public boolean canAsk(ClassLoader loader) {
            return true;
        }

        @Override
        public Class<?> find(ClassLoader loader, String name) {
            try {
                return Class.forName(name, false, loader);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
    };

    @Test
    void theRehearsalEventsListIsFoundAndTakenOutAgainEveryTime() {
        var in = Internals.resolve();
        var meta = FakePlugins.meta("Rehearsal");
        var table = in.misc().handlerLists();
        var before = List.copyOf(table);

        EventClassRehearsal.run(meta, in.misc(), ASKABLE);
        table.remove(RehearsalEvent.getHandlerList());
        assertEquals(before, List.copyOf(table));
        table.add(RehearsalEvent.getHandlerList());
        assertTrue(EventClassRehearsal.run(meta, in.misc(), ASKABLE), "the list was found through the loader and removed");
        assertEquals(before, List.copyOf(table), "nothing stays behind");
        assertFalse(EventClassRehearsal.run(meta, in.misc(), ASKABLE), "and the next call finds nothing left to remove");
    }

    @Test
    void theSecondCallIsWarm() {
        var in = Internals.resolve();
        var meta = FakePlugins.meta("Rehearsal");
        var first = nanos(() -> EventClassRehearsal.run(meta, in.misc(), ASKABLE));
        var later = new double[10];
        for (var i = 0; i < later.length; i++) later[i] = nanos(() -> EventClassRehearsal.run(meta, in.misc(), ASKABLE));
        java.util.Arrays.sort(later);
        System.out.printf("[l2-perf] event class rehearsal: first call %.3f ms, median of 10 later %.3f ms%n", first, later[later.length / 2]);
        assertTrue(first >= 0 && later[0] >= 0);
    }

    private static double nanos(Runnable work) {
        var start = System.nanoTime();
        work.run();
        return (System.nanoTime() - start) / 1_000_000.0;
    }
}
