package kr.hirest.plugman.paper.clean;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server catches up with removed recipes once, at the end, and not at all when it has done so already. */
class RecipeRefreshTest {
    private static final class Fake implements RecipeRefresh.Table {
        Object manager = new Object();
        Object derived = new Object();
        int refreshed;

        @Override
        public Object manager() {
            return manager;
        }

        @Override
        public Object derived() {
            return derived;
        }

        @Override
        public void refresh() {
            refreshed++;
            derived = new Object();
        }
    }

    private final Fake table = new Fake();
    private final RecipeRefresh refresh = new RecipeRefresh(table);

    @Test
    void manyRemovalsAreOneRefreshAndTheSecondEndDoesNothing() {
        assertFalse(refresh.finish());
        refresh.removed();
        refresh.removed();
        assertEquals(0, table.refreshed, "not in the removal");
        assertTrue(refresh.finish());
        assertFalse(refresh.finish());
        assertEquals(1, table.refreshed);
    }

    @Test
    void theNewInstanceThatAddsItsRecipesHasDoneIt() {
        refresh.removed();
        table.refresh();
        assertFalse(refresh.finish());
        assertEquals(1, table.refreshed);
    }

    @Test
    void aRemovalAfterTheLastRefreshStillNeedsOne() {
        refresh.removed();
        table.refresh();
        refresh.removed();
        assertTrue(refresh.finish());
        assertEquals(2, table.refreshed);
    }

    @Test
    void aDataReloadMadeAnotherManager() {
        refresh.removed();
        table.manager = new Object();
        assertFalse(refresh.finish());
        assertEquals(0, table.refreshed);
    }

    @Test
    void aServerThatDoesNotTellGetsTheRefresh() {
        table.derived = null;
        refresh.removed();
        assertTrue(refresh.finish());
    }
}
