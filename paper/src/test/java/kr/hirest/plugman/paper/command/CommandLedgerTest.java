package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.plugin.configuration.PluginMeta;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandLedgerTest {
    private final CommandLedger ledger = new CommandLedger();
    private final PluginMeta a = new PluginDescriptionFile("A", "1", "x.M");
    private final PluginMeta b = new PluginDescriptionFile("B", "1", "x.M");
    private final PluginMeta c = new PluginDescriptionFile("C", "1", "x.M");
    private final Object dispatcher = new Object();

    private static CommandNode<CommandSourceStack> node(String name) {
        return LiteralArgumentBuilder.<CommandSourceStack>literal(name).build();
    }

    @Test
    void anEntryIsFoundByOwnerAndLabelAndReplacedByTheNextOfTheSameKey() {
        var vanilla = node("L");
        var first = new CommandLedger.Displacement(a, "L", node("L"), vanilla, null, dispatcher);
        var second = new CommandLedger.Displacement(a, "L", node("L"), vanilla, null, dispatcher);
        ledger.record(first);
        ledger.record(second);
        assertEquals(1, ledger.all().size());
        assertSame(second, ledger.find(a, "L").orElseThrow());
        assertTrue(ledger.find(b, "L").isEmpty());
        assertTrue(ledger.find(a, "M").isEmpty());
    }

    @Test
    void nodesThatAreEqualByContentAreNotTheSameNode() {
        var one = node("L");
        var twin = node("L");
        assertEquals(one, twin);
        var entry = new CommandLedger.Displacement(a, "L", one, node("V"), null, dispatcher);
        var other = new CommandLedger.Displacement(b, "L", twin, one, a, dispatcher);
        ledger.record(entry);
        ledger.record(other);
        assertTrue(ledger.above(entry).isPresent());
        assertSame(other, ledger.above(entry).orElseThrow());
        assertTrue(ledger.above(other).isEmpty());
        ledger.tagBootstrap(one);
        assertTrue(ledger.isBootstrap(one));
        assertFalse(ledger.isBootstrap(twin));
        ledger.untag(one);
        assertFalse(ledger.isBootstrap(one));
    }

    @Test
    void relinkGivesTheUpperEntryWhatTheLowerOneDisplacedAndRemovesTheLowerOne() {
        var vanilla = node("V");
        var na = node("A");
        var nb = node("B");
        var lower = new CommandLedger.Displacement(a, "L", na, vanilla, null, dispatcher);
        var upper = new CommandLedger.Displacement(b, "L", nb, na, a, dispatcher);
        ledger.record(lower);
        ledger.record(upper);
        ledger.relink(upper, lower);
        assertEquals(1, ledger.all().size());
        var now = ledger.find(b, "L").orElseThrow();
        assertSame(vanilla, now.displaced());
        assertEquals(null, now.displacedOwner());
        assertSame(nb, now.installed());
    }

    @Test
    void dropForRemovesEntriesOfTheOwnerAndEntriesThatDisplacedIt() {
        ledger.record(new CommandLedger.Displacement(a, "L", node("1"), node("v"), null, dispatcher));
        ledger.record(new CommandLedger.Displacement(b, "M", node("2"), node("3"), a, dispatcher));
        ledger.record(new CommandLedger.Displacement(c, "N", node("4"), node("5"), b, dispatcher));
        assertEquals(2, ledger.dropFor(a));
        assertEquals(List.of("N"), ledger.all().stream().map(CommandLedger.Displacement::label).toList());
        assertEquals(1, ledger.dropFor(c));
        assertTrue(ledger.all().isEmpty());
    }

    @Test
    void aSnapshotLivesByLowerCaseNameAndSurvivesDropFor() {
        ledger.beginOperation();
        var snapshot = new CommandLedger.Snapshot("PlugIn", Set.of("a"), Set.of("b"), Map.of(), dispatcher);
        ledger.remember(snapshot);
        ledger.dropFor(a);
        assertSame(snapshot, ledger.recall("plugin").orElseThrow());
        ledger.forget("PLUGIN");
        assertTrue(ledger.recall("PlugIn").isEmpty());
    }

    @Test
    void clearForgetsEveryNodeAfterADataReloadAndKeepsTheLabelNames() {
        ledger.beginOperation();
        ledger.record(new CommandLedger.Displacement(a, "L", node("1"), node("v"), null, dispatcher));
        var restored = new CommandLedger.Restored(node("L"), true, null, null);
        ledger.remember(new CommandLedger.Snapshot("A", Set.of("L"), Set.of(), Map.of("L", restored), dispatcher));
        var tagged = node("t");
        ledger.tagBootstrap(tagged);
        ledger.clear();
        assertTrue(ledger.all().isEmpty());
        // N5 (d) of the re-check: a plugin that reloads data while it is enabling still gets the labels it held, by name
        assertEquals(Set.of("L"), ledger.recall("A").orElseThrow().owned());
        assertTrue(ledger.recall("A").orElseThrow().restored().isEmpty());
        assertFalse(ledger.isBootstrap(tagged));
    }

    @Test
    void marksPutBackTheSameObjectsForReplacedAndRemovedLabelsOnly() {
        var sim = new Sim();
        var vanilla = sim.vanilla("tp");
        var keep = sim.vanilla("keep");
        var marks = CommandMarks.take(sim);
        sim.nms.getRoot().removeCommand("tp");
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("tp").build());
        sim.nms.getRoot().removeCommand("minecraft:tp");
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("extra").build());
        assertEquals(Set.of("tp", "minecraft:tp"), Set.copyOf(marks.differing(sim)));
        assertEquals(List.of("extra"), marks.added(sim));

        var back = marks.putBack(sim);

        assertEquals(Set.of("tp", "minecraft:tp"), Set.copyOf(back));
        assertSame(vanilla, sim.at("tp"));
        assertSame(keep, sim.at("keep"));
        assertTrue(marks.differing(sim).isEmpty());
        assertSame(sim.nms, marks.dispatcher());
    }
}
