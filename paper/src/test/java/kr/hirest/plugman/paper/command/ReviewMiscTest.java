package kr.hirest.plugman.paper.command;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings 14 and 15 of the L3 review. */
class ReviewMiscTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);

    @Test
    void aChildThatAnotherPluginMergedIntoANodeTheLedgerHoldsIsPrunedWhenThatPluginUnloads() {
        var c = sim.plugin("C");
        var vanilla = sim.vanilla("tp");
        c.mergeChild("tp", "cx");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("tp");
        assertEquals(List.of("tp"), precedence.apply(marks, t).overridden());
        assertNotNull(vanilla.getChild("cx"), "the displaced node is held by the ledger, not in the tree");

        cleaner.unload(c);

        assertNull(vanilla.getChild("cx"));
    }

    @Test
    void aResultLetsGoOfTheOldNodesWhenItIsClosedAndKeepsWhatTheEngineReports() {
        var a = sim.plugin("A");
        a.bukkit("foo", "f");
        var result = cleaner.unload(a);
        assertFalse(result.removed().isEmpty());
        var counts = result.counts();
        var labels = List.copyOf(result.removedLabels());

        result.close();

        assertTrue(result.removed().isEmpty());
        assertEquals(counts, result.counts());
        assertEquals(labels, result.removedLabels());
        assertEquals(4, labels.size());
    }
}
