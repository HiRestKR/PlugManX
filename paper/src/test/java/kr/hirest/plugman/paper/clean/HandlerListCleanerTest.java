package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import kr.hirest.plugman.paper.testkit.Marker;
import kr.hirest.plugman.paper.testkit.OwnedEvent;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandlerListCleanerTest {
    private static final String EVENT = OwnedEvent.class.getName();
    private final ArrayList<HandlerList> table = new ArrayList<>();
    private final IsolatedLoader own = new IsolatedLoader(OwnedEvent.class, Marker.class);
    private final TargetRef target = new TargetRef(FakePlugins.meta("Target"), null, List.of(own));

    private HandlerListCleaner cleaner(java.util.function.BiFunction<ClassLoader, String, Class<?>> ask, java.util.function.Predicate<ClassLoader> can) {
        return new HandlerListCleaner(() -> table, can, ask, () -> List.of(EVENT, "x.NotLoaded", Marker.class.getName()));
    }

    private Class<?> loaded() throws ClassNotFoundException {
        return own.loadClass(EVENT);
    }

    @Test
    void theListOfALoadedOwnEventClassIsCollectedBeforeAndRemovedAfter() throws Exception {
        var foreign = new HandlerList();
        Internals.resolve().misc().handlerLists().remove(foreign);
        table.add(foreign);
        var cleaner = cleaner((loader, name) -> name.equals(EVENT) ? loadedOrFail() : null, loader -> true);

        var collect = new Cleaner(List.of(cleaner.collect()), reason -> "").run(target);
        assertEquals(List.of(), collect.failures());
        var theirs = (HandlerList) loaded().getMethod("getHandlerList").invoke(null);
        try {
            table.add(theirs);
            var again = new Cleaner(List.of(cleaner.collect()), reason -> "").run(target);
            assertEquals(List.of(), again.failures());
            var remove = new Cleaner(List.of(cleaner.remove()), reason -> "").run(target);
            assertEquals(List.of(new CleanCount("handler-lists", 1)), remove.counts());
            assertEquals(List.of(foreign), table, "only the target's list went");
            assertEquals(List.of(), new Cleaner(List.of(cleaner.remove()), reason -> "").run(target).counts(), "the kept lists were dropped");
        } finally {
            Internals.resolve().misc().handlerLists().remove(theirs);
        }
    }

    private Class<?> loadedOrFail() {
        try {
            return loaded();
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void classesThatAreNotLoadedNotEventsOrNotOwnedAreSkipped() throws Exception {
        var elsewhere = OwnedEvent.class;
        table.add(OwnedEvent.getHandlerList());
        var cleaner = cleaner((loader, name) -> name.equals(EVENT) ? elsewhere : name.equals(Marker.class.getName()) ? Marker.class : null, loader -> true);
        var report = new Cleaner(List.of(cleaner.collect(), cleaner.remove()), reason -> "").run(target);
        assertEquals(List.of(), report.failures());
        assertEquals(List.of(), report.counts(), "the event class was defined by another loader, the marker is no event");
        assertEquals(List.of(OwnedEvent.getHandlerList()), table, "the list of a class from another loader stays");
    }

    @Test
    void aLoaderThatCannotBeAskedIsSkipped() {
        var cleaner = cleaner((loader, name) -> {
            throw new AssertionError("must not be asked");
        }, loader -> false);
        var report = new Cleaner(List.of(cleaner.collect(), cleaner.remove()), reason -> "").run(target);
        assertEquals(List.of(), report.failures());
    }

    @Test
    void removeWithoutCollectChangesNothing() {
        var kept = new HandlerList();
        Internals.resolve().misc().handlerLists().remove(kept);
        table.add(kept);
        var report = new Cleaner(List.of(cleaner((l, n) -> null, l -> true).remove()), reason -> "").run(target);
        assertEquals(List.of(), report.counts());
        assertSame(kept, table.getFirst());
        assertTrue(report.failures().isEmpty());
    }
}
