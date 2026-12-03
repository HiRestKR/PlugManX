package kr.hirest.plugman.paper.command;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which node a label gets back when its holder leaves. */
class CommandRestoreTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);

    private io.papermc.paper.plugin.configuration.PluginMeta apiMeta(String label) {
        return sim.at(label).wrappedCached.apiCommandMeta.pluginMeta();
    }

    @Test
    void twoBukkitPluginsOnOneLabelFirstComesFirstServedInBothOrders() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.bukkit("dup");
        b.bukkit("dup");
        assertEquals("A", sim.who("dup"));
        assertEquals("B", sim.who("b:dup"));
        var twin = sim.at("b:dup");

        var result = cleaner.unload(a);
        sim.unlist(a);

        assertEquals(List.of("dup"), result.restored());
        assertEquals("B", sim.who("dup"));
        assertSame(twin, sim.at("b:dup"));
        assertNull(sim.at("a:dup"));

        var again = cleaner.unload(b);
        assertEquals(Set.of("dup", "b:dup"), again.removed().stream().map(CommandCleaner.Removed::label).collect(java.util.stream.Collectors.toSet()));
        assertNull(sim.at("dup"));
    }

    @Test
    void theLoserOfALabelLeavesWithoutDisturbingTheHolder() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.bukkit("dup");
        a.bukkit("dup");
        var holder = sim.at("dup");
        var before = sim.ids();
        var result = cleaner.unload(a);
        assertEquals(List.of(), result.restored());
        assertSame(holder, sim.at("dup"));
        assertEquals("B", sim.who("dup"));
        assertNull(sim.at("a:dup"));
        sim.assertOthersSame(before, "a:dup");
    }

    @Test
    void twoBrigadierPluginsOnOneLabelTheLastWinsAndTheFirstComesBackFromItsTwin() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.api("dup", "da");
        b.api("dup");
        assertEquals("B", sim.who("dup"));
        var twin = sim.at("a:dup");

        var result = cleaner.unload(b);
        sim.unlist(b);

        assertEquals(List.of("dup"), result.restored());
        assertEquals("A", sim.who("dup"));
        assertSame(a.meta, apiMeta("dup"));
        assertNotSame(twin, sim.at("dup"));
        assertSame(twin, sim.at("a:dup"));
        assertNotNull(sim.at("dup").getChild("sub"));
        assertEquals("A", sim.who("da"));
    }

    @Test
    void theBestTwinWinsPluginBrigadierThenBukkitThenBootstrapThenInternalAndACopyIsOwnedLater() {
        var t = sim.plugin("T");
        var x = sim.plugin("X");
        var y = sim.plugin("Y");
        var z = sim.plugin("Z");
        sim.vanilla("L");
        sim.internalApi("L");
        sim.map.put("y:L", y.makeBukkit("L"));
        z.api("L");
        x.bootstrapApi("L");
        t.take("L");
        var twins = sim.ids();
        assertEquals("T", sim.who("L"));

        assertEquals(List.of("L"), cleaner.unload(t).restored());
        sim.unlist(t);
        assertEquals("Z", sim.who("L"));
        assertSame(z.meta, apiMeta("L"));

        // the copy made by the first restore is recognised as Z's and goes with Z
        var second = cleaner.unload(z);
        sim.unlist(z);
        assertEquals(List.of("L"), second.restored());
        assertTrue(second.removed().stream().anyMatch(r -> r.label().equals("L")));
        assertEquals("Y", sim.who("L"));

        cleaner.unload(y);
        sim.unlist(y);
        assertEquals("X", sim.who("L"));
        assertSame(x.meta, apiMeta("L"));

        cleaner.unload(x);
        sim.unlist(x);
        assertEquals("internal", sim.who("L"));
        assertSame(twins.get("paper:L"), sim.at("paper:L"));
        assertSame(twins.get("minecraft:L"), sim.at("minecraft:L"));
    }

    @Test
    void aBootstrapTwinOnlyLosesToPluginAndBukkitTwins() {
        var t = sim.plugin("T");
        var x = sim.plugin("X");
        sim.vanilla("L");
        x.bootstrapApi("L");
        t.take("L");
        assertEquals(List.of("L"), cleaner.unload(t).restored());
        assertEquals("X", sim.who("L"));
    }

    @Test
    void aVanillaTwinIsTheLastResortAndIsCopiedNotShared() {
        var t = sim.plugin("T");
        sim.vanilla("L");
        t.take("L");
        assertEquals(List.of("L"), cleaner.unload(t).restored());
        assertEquals("vanilla", sim.who("L"));
        assertNotSame(sim.at("minecraft:L"), sim.at("L"));
        assertSame(sim.at("minecraft:L").getCommand(), sim.at("L").getCommand());
    }

    @Test
    void vanillaNodesThatTheApiMirrorWrappedInAShadowAreStillVanillaAndStillRestored() {
        var t = sim.plugin("T");
        sim.vanilla("L");
        sim.api.getRoot().getChild("L");
        sim.api.getRoot().getChild("minecraft:L");
        assertNotNull(sim.at("L").wrappedCached);
        assertNull(sim.at("L").wrappedCached.apiCommandMeta);
        assertNotNull(sim.at("minecraft:L").wrappedCached);
        t.take("L");

        assertEquals(List.of("L"), cleaner.unload(t).restored());

        assertEquals("vanilla", sim.who("L"));
        assertNotSame(sim.at("minecraft:L"), sim.at("L"));
        assertSame(sim.at("minecraft:L").getCommand(), sim.at("L").getCommand());
        assertEquals(NodeOwner.Kind.VANILLA, new NodeOwner(sim).classify(sim.at("L"), t).kind());
    }

    @Test
    void aVanillaLabelThatThePluginOverrodeComesBackAsTheOriginalNodeFromTheLedger() {
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("tp");
        t.api("tp");
        sim.ledger.record(new CommandLedger.Displacement(t.meta, "tp", sim.at("tp"), vanilla, null, sim.nms));
        assertEquals("T", sim.who("tp"));

        var result = cleaner.unload(t);

        assertSame(vanilla, sim.at("tp"));
        assertEquals(List.of("tp"), result.restored());
        assertEquals(List.of(), sim.ledger.all());
    }

    @Test
    void aLedgerEntryOfAReplacedDispatcherIsIgnoredAndTheTwinIsUsed() {
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("tp");
        t.api("tp");
        sim.ledger.record(new CommandLedger.Displacement(t.meta, "tp", sim.at("tp"), vanilla, null, new Object()));
        cleaner.unload(t);
        assertNotSame(vanilla, sim.at("tp"));
        assertEquals("vanilla", sim.who("tp"));
    }

    @Test
    void aLedgerEntryWhoseDisplacedOwnerIsGoneFallsBackToTheTwins() {
        var t = sim.plugin("T");
        var gone = sim.plugin("G");
        var heir = sim.plugin("H");
        gone.api("L");
        heir.api("L");
        var displaced = sim.at("L");
        t.take("L");
        sim.ledger.record(new CommandLedger.Displacement(t.meta, "L", sim.at("L"), displaced, gone.meta, sim.nms));
        sim.unlist(gone);
        cleaner.unload(t);
        assertEquals("H", sim.who("L"));
    }

    @Test
    void aChainOfThreeIsRelinkedWhenTheMiddleLeavesThenTheTopThenTheBottom() {
        var vanilla = sim.vanilla("L");
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var c = sim.plugin("C");
        a.take("L");
        var na = sim.at("L");
        b.take("L");
        var nb = sim.at("L");
        c.take("L");
        var nc = sim.at("L");
        sim.ledger.record(new CommandLedger.Displacement(a.meta, "L", na, vanilla, null, sim.nms));
        sim.ledger.record(new CommandLedger.Displacement(b.meta, "L", nb, na, a.meta, sim.nms));
        sim.ledger.record(new CommandLedger.Displacement(c.meta, "L", nc, nb, b.meta, sim.nms));

        var middle = cleaner.unload(b);
        sim.unlist(b);
        assertEquals(List.of(), middle.restored());
        assertSame(nc, sim.at("L"));
        assertSame(na, sim.ledger.find(c.meta, "L").orElseThrow().displaced());
        assertSame(a.meta, sim.ledger.find(c.meta, "L").orElseThrow().displacedOwner());
        assertTrue(sim.ledger.find(b.meta, "L").isEmpty());

        cleaner.unload(c);
        sim.unlist(c);
        assertSame(na, sim.at("L"));

        cleaner.unload(a);
        sim.unlist(a);
        assertSame(vanilla, sim.at("L"));
        assertEquals(List.of(), sim.ledger.all());
    }

    @Test
    void aChainOfThreeIsRelinkedWhenTheBottomLeavesFirst() {
        var vanilla = sim.vanilla("L");
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var c = sim.plugin("C");
        a.take("L");
        var na = sim.at("L");
        b.take("L");
        var nb = sim.at("L");
        c.take("L");
        var nc = sim.at("L");
        sim.ledger.record(new CommandLedger.Displacement(a.meta, "L", na, vanilla, null, sim.nms));
        sim.ledger.record(new CommandLedger.Displacement(b.meta, "L", nb, na, a.meta, sim.nms));
        sim.ledger.record(new CommandLedger.Displacement(c.meta, "L", nc, nb, b.meta, sim.nms));

        cleaner.unload(a);
        sim.unlist(a);
        assertSame(nc, sim.at("L"));
        assertSame(vanilla, sim.ledger.find(b.meta, "L").orElseThrow().displaced());
        assertNull(sim.ledger.find(b.meta, "L").orElseThrow().displacedOwner());

        cleaner.unload(c);
        sim.unlist(c);
        assertSame(nb, sim.at("L"));
        cleaner.unload(b);
        sim.unlist(b);
        assertSame(vanilla, sim.at("L"));
    }

    @Test
    void theSnapshotKeepsOwnedShadowedAndRestoredLabelsByNameAfterTheLedgerIsDropped() {
        var t = sim.plugin("T");
        var x = sim.plugin("X");
        var y = sim.plugin("Y");
        x.api("L");
        y.bukkit("m");
        t.take("L");
        t.bukkit("m");
        t.api("N", "n");
        assertEquals("Y", sim.who("m"));
        assertEquals("T", sim.who("t:m"));

        var result = cleaner.unload(t);

        var snapshot = sim.ledger.recall("t").orElseThrow();
        assertEquals(result.snapshot().owned(), snapshot.owned());
        assertEquals(Set.of("L", "t:m", "N", "t:N", "n", "t:n"), snapshot.owned());
        assertEquals(Set.of("m"), snapshot.shadowed());
        assertEquals(Set.of("L"), snapshot.restored().keySet());
        assertSame(sim.at("L"), snapshot.restored().get("L").node());
        assertEquals("X", sim.who("L"));
        assertEquals("Y", sim.who("m"));
        sim.ledger.dropFor(t.meta);
        assertTrue(sim.ledger.recall("T").isPresent());
        sim.ledger.forget("T");
        assertTrue(sim.ledger.recall("t").isEmpty());
    }
}
