package kr.hirest.plugman.paper.clean;

import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import kr.hirest.plugman.paper.testkit.IsolatedLoader;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuiOwnerLedgerTest {
    private final GuiOwnerLedger ledger = new GuiOwnerLedger();
    private final IsolatedLoader opener = new IsolatedLoader();
    private final IsolatedLoader caller = new IsolatedLoader();
    private final UUID player = UUID.randomUUID();

    private static TargetRef target(ClassLoader loader) {
        return new TargetRef(FakePlugins.meta("Target"), null, List.of(loader));
    }

    @Test
    void everyLoaderOnTheStackOwnsTheOpenViewUntilItIsReplacedOrForgotten() {
        ledger.record(player, List.of(opener, caller));
        assertTrue(ledger.openedBy(player, target(opener)));
        assertTrue(ledger.openedBy(player, target(caller)));
        assertFalse(ledger.openedBy(player, target(new IsolatedLoader())));
        assertFalse(ledger.openedBy(UUID.randomUUID(), target(opener)));

        ledger.record(player, List.of(caller));
        assertFalse(ledger.openedBy(player, target(opener)), "a new open replaces the entry");
        ledger.record(player, List.of());
        assertEquals(0, ledger.size(), "a view without a plugin on the stack leaves no entry");
        ledger.record(player, List.of(opener));
        ledger.forget(player);
        assertFalse(ledger.openedBy(player, target(opener)));
    }
}
