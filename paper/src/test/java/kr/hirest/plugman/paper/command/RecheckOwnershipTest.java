package kr.hirest.plugman.paper.command;

import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import kr.hirest.plugman.core.model.MessageKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings N1 to N4 and N6 of the re-check: redirects of others, server requirements, kept nodes, twins, code-less nodes. */
class RecheckOwnershipTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);

    private static boolean ownedBy(Sim.Sp plugin, Object code) {
        return code != null && plugin.classOwned(code);
    }

    private static List<List<Object>> residues(CommandCleaner.Result result, MessageKey key) {
        return result.residues().stream().filter(r -> r.key() == key).map(r -> r.args()).toList();
    }

    // ---- N1: redirects of other plugins

    @Test
    void anotherPluginsApiRedirectIntoTheTargetIsNotRemovedWithIt() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.api("aheal");
        b.apiRedirect("bheal", "aheal");
        var bheal = sim.at("bheal");
        var twin = sim.at("b:bheal");
        assertSame(sim.at("aheal"), bheal.getRedirect(), "the redirect points at the node in the tree");

        var result = cleaner.unload(a);

        assertSame(bheal, sim.at("bheal"));
        assertSame(twin, sim.at("b:bheal"));
        assertFalse(result.removedLabels().contains("bheal"));
        assertTrue(residues(result, MessageKey.RESIDUE_COMMAND_REDIRECT).contains(List.of("bheal", "B")), result.residues().toString());
    }

    @Test
    void aRedirectIntoANodeThatTheTargetOnlyMergedIntoStays() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.raw("bnode");
        b.rawRedirect("b2", sim.at("bnode"));
        a.mergeCommand("bnode");
        var b2 = sim.at("b2");

        var result = cleaner.unload(a);

        assertSame(b2, sim.at("b2"));
        assertFalse(result.removedLabels().contains("b2"));
    }

    @Test
    void aCodeLessRedirectChildInsideAnotherPluginsTreeIsReportedAndNotRemoved() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.raw("aheal");
        b.apiWithRedirectChild("bcmd", "go", "aheal");
        var go = sim.at("bcmd").getChild("go");
        assertSame(sim.at("aheal"), go.getRedirect());

        var result = cleaner.unload(a);

        assertSame(go, sim.at("bcmd").getChild("go"));
        // the child is shared by the label and its namespaced twin; it is reported once, under the one walked first
        var reported = residues(result, MessageKey.RESIDUE_COMMAND_REDIRECT);
        assertTrue(reported.contains(List.of("bcmd", "B")) || reported.contains(List.of("b:bcmd", "B")), result.residues().toString());
    }

    @Test
    void aRedirectIntoANodeOfTheTargetThatTheTargetItselfReplacedGoesWithIt() {
        var t = sim.plugin("T");
        t.raw("heal");
        t.rawRedirect("ta", sim.at("t:heal"));
        // the plugin registers the same command through the API afterwards: the raw twin leaves the tree, the redirect keeps it
        t.api("heal");
        assertNotSame(sim.at("t:heal"), sim.at("ta").getRedirect());

        cleaner.unload(t);

        assertNull(sim.at("ta"), "it could only run code of the unloaded instance");
    }

    // ---- N2: a requirement that no plugin defined is not foreign code

    @Test
    void aRawCommandBehindAServerRequirementIsTheTargets() {
        var t = sim.plugin("T");
        t.rawGuarded("foo");

        var result = cleaner.unload(t);

        assertNull(sim.at("foo"));
        assertEquals(List.of("foo"), result.removedLabels());
        assertEquals(List.of(), result.residues());
    }

    @Test
    void aRootBehindAServerRequirementWhoseChildrenAloneExecuteIsTheTargets() {
        var t = sim.plugin("T");
        t.rawGuardedGroup("foo");

        var result = cleaner.unload(t);

        assertNull(sim.at("foo"));
        assertEquals(List.of(), result.residues());
    }

    @Test
    void aRedirectBehindAServerRequirementGoesWithItsTarget() {
        var t = sim.plugin("T");
        t.raw("heal");
        t.rawGuardedRedirect("ta", sim.at("heal"));

        cleaner.unload(t);

        assertNull(sim.at("ta"));
    }

    @Test
    void aVanillaRootKeepsItsNodeWhateverTheTargetMergedOntoIt() {
        var stop = sim.vanillaGuarded("stop");
        var twin = sim.at("minecraft:stop");
        var t = sim.plugin("T");
        t.mergeCommand("stop");
        t.mergeChild("stop", "now");

        var result = cleaner.unload(t);

        assertSame(stop, sim.at("stop"));
        assertSame(twin, sim.at("minecraft:stop"));
        assertNull(stop.getChild("now"));
        assertFalse(result.removedLabels().contains("stop"));
    }

    // ---- N4: the command comes back from the twin

    @Test
    void aVanillaRootThatTheTargetMergedItsCommandOverGetsTheCommandOfItsTwinBack() {
        var stop = sim.vanillaGuarded("stop");
        var original = stop.getCommand();
        var t = sim.plugin("T");
        t.mergeCommand("stop");
        assertTrue(ownedBy(t, stop.getCommand()));

        var result = cleaner.unload(t);

        assertSame(stop, sim.at("stop"));
        assertSame(original, stop.getCommand());
        assertEquals(List.of(), residues(result, MessageKey.RESIDUE_COMMAND_OVERWRITTEN));
    }

    @Test
    void anotherPluginsApiRootGetsTheCommandOfItsNamespacedTwinBack() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        var heal = sim.at("heal");
        var original = heal.getCommand();
        t.mergeCommand("heal");
        assertTrue(ownedBy(t, heal.getCommand()));

        var result = cleaner.unload(t);

        assertSame(heal, sim.at("heal"));
        assertSame(original, heal.getCommand());
        assertEquals(List.of(), residues(result, MessageKey.RESIDUE_COMMAND_OVERWRITTEN));
    }

    @Test
    void anotherPluginsBukkitRootRunsItsOwnCommandAgain() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        var command = b.bukkit("heal");
        var heal = sim.at("heal");
        t.mergeCommand("heal");

        cleaner.unload(t);

        assertSame(heal, sim.at("heal"));
        assertInstanceOf(BukkitCommandNode.BukkitBrigCommand.class, heal.getCommand());
        assertSame(command, sim.commandBehind(heal.getCommand()));
    }

    @Test
    void aNodeWithoutATwinLosesTheCommandAndIsReported() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.rawGroup("x");
        t.mergeCommand("x");

        var result = cleaner.unload(t);

        assertNull(sim.at("x").getCommand());
        assertEquals(List.of(List.of("x", "B")), residues(result, MessageKey.RESIDUE_COMMAND_OVERWRITTEN));
    }

    @Test
    void aFreshLoadThatMergesOverAVanillaRootOverridesItAsAtStartAndTheUnloadUndoesIt() {
        var stop = sim.vanillaGuarded("stop");
        var original = stop.getCommand();
        var twinCommand = sim.at("minecraft:stop").getCommand();
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeCommand("stop");

        var outcome = precedence.apply(marks, t);

        assertTrue(ownedBy(t, stop.getCommand()), "vanilla labels are overridden as at start");
        assertEquals(List.of(), outcome.overwritten());
        assertEquals(List.of("stop"), outcome.overridden());
        assertSame(twinCommand, sim.at("minecraft:stop").getCommand());

        var result = cleaner.unload(t);
        assertSame(stop, sim.at("stop"));
        assertSame(original, stop.getCommand());
        assertEquals(List.of(), result.residues());
    }

    @Test
    void aFailedLoadTakesItsCommandOffAVanillaRootToo() {
        var stop = sim.vanillaGuarded("stop");
        var original = stop.getCommand();
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeCommand("stop");

        cleaner.abandonLoad(t, marks);

        assertSame(original, stop.getCommand());
    }

    // ---- N6: nodes without a command are marked too

    @Test
    void aCommandMergedOntoARootThatHadNoneIsTakenOffAgain() {
        var b = sim.plugin("B");
        b.rawGroup("x");
        var x = sim.at("x");
        var marks = precedence.begin("T");
        assertTrue(marks.knows(x), "a node without a command was in the tree as well");
        var t = sim.plugin("T");
        t.mergeCommand("x");
        assertTrue(ownedBy(t, x.getCommand()));

        var outcome = precedence.apply(marks, t);

        assertNull(x.getCommand());
        assertEquals(List.of("x"), outcome.overwritten());
    }

    @Test
    void aFailedLoadDoesNotRemoveACodeLessChildThatItMergedACommandOnto() {
        var b = sim.plugin("B");
        b.raw("target");
        b.rawGroup("x");
        b.mergeRedirectChild("x", "go", sim.at("target"));
        var go = sim.at("x").getChild("go");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeChild("x", "go");
        assertTrue(ownedBy(t, go.getCommand()));

        cleaner.abandonLoad(t, marks);

        assertSame(go, sim.at("x").getChild("go"));
        assertNull(go.getCommand());
    }

    // ---- N3: a node of the target that must stay for the children of others

    @Test
    void aRootOfTheTargetThatAnotherPluginMergedAChildIntoIsRebuiltWithoutTheTargetsCode() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.raw("x");
        b.mergeChild("x", "bsub");
        var old = sim.at("x");
        var bsub = old.getChild("bsub");

        var result = cleaner.unload(t);

        var now = sim.at("x");
        assertNotNull(now);
        assertNotSame(old, now);
        assertFalse(ownedBy(t, now.getRequirement()), "the requirement of the old instance decides nothing any more");
        assertNull(now.getCommand());
        assertSame(bsub, now.getChild("bsub"));
        assertNull(now.getChild("sub"), "the target's own child went");
        assertNull(sim.at("t:x"));
        assertTrue(result.removedLabels().contains("x"), "the label was the target's; only the part of the others stays");
    }

    @Test
    void theChildrenOfOthersBelowABukkitOrApiRootOfTheTargetStayUnderTheLabel() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.bukkit("tb");
        t.api("ta");
        b.mergeChild("tb", "bsub");
        b.mergeChild("ta", "bsub");
        var underBukkit = sim.at("tb").getChild("bsub");
        var underApi = sim.at("ta").getChild("bsub");

        cleaner.unload(t);

        assertSame(underBukkit, sim.at("tb").getChild("bsub"));
        assertSame(underApi, sim.at("ta").getChild("bsub"));
        assertEquals(1, sim.at("tb").getChildren().size());
        assertNull(sim.at("ta").getCommand());
        assertNull(sim.at("t:ta"));
    }

    @Test
    void aFreshLoadAfterwardsDoesNotTakeTheLabelThatHoldsTheChildrenOfOthers() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.api("ta");
        b.mergeChild("ta", "bsub");
        var bsub = sim.at("ta").getChild("bsub");
        cleaner.unload(t);
        sim.unlist(t);
        var kept = sim.at("ta");
        precedence.settle();
        sim.ledger.endOperation();
        sim.ledger.beginOperation();

        var marks = precedence.begin("T");
        var again = sim.plugin("T");
        again.api("ta");
        var outcome = precedence.apply(marks, again);

        // the label is not the server's and its owner cannot be told, so the new plugin keeps its namespaced label only
        assertSame(kept, sim.at("ta"));
        assertSame(bsub, sim.at("ta").getChild("bsub"));
        assertEquals("T", sim.who("t:ta"));
        assertEquals(List.of("ta"), outcome.yielded());
    }

    @Test
    void theChildrenOfOthersGoToTheNodeThatTheLabelIsRestoredTo() {
        var tp = sim.vanillaGuarded("tp");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("tp");
        precedence.apply(marks, t);
        var b = sim.plugin("B");
        b.mergeChild("tp", "bsub");
        var bsub = sim.at("tp").getChild("bsub");

        cleaner.unload(t);

        assertSame(tp, sim.at("tp"), "the vanilla node is back");
        assertSame(bsub, tp.getChild("bsub"));
        assertNull(sim.at("minecraft:tp").getChild("bsub"));
    }

    @Test
    void aChildOfTheTargetThatAnotherPluginMergedBelowIsRebuiltWithoutTheTargetsCode() {
        var tp = sim.vanillaGuarded("tp");
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.mergeGuardedChild("tp", "tx");
        b.mergeGrandchild("tp", "tx", "deep");
        var old = tp.getChild("tx");
        var deep = old.getChild("deep");
        assertTrue(ownedBy(t, old.getRequirement()));

        cleaner.unload(t);

        var now = tp.getChild("tx");
        assertNotNull(now);
        assertNotSame(old, now);
        assertFalse(ownedBy(t, now.getRequirement()));
        assertNull(now.getCommand());
        assertSame(deep, now.getChild("deep"));
        assertSame(tp, sim.at("tp"));
    }

    @Test
    void aRebuiltChildWaitsWhileAClientTreeIsBeingBuilt() {
        var tp = sim.vanillaGuarded("tp");
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.mergeGuardedChild("tp", "tx");
        b.mergeGrandchild("tp", "tx", "deep");
        var old = tp.getChild("tx");
        sim.builds = true;

        var result = cleaner.unload(t);
        assertSame(old, tp.getChild("tx"));
        assertTrue(result.prunePending());

        sim.builds = false;
        cleaner.pruneChildren(t);
        assertNotSame(old, tp.getChild("tx"));
        assertFalse(ownedBy(t, tp.getChild("tx").getRequirement()));
    }

    @Test
    void aReloadPutsTheTargetsOwnNodeWhereTheRebuiltOneWasAndKeepsTheChildrenOfOthers() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.raw("x");
        b.mergeChild("x", "bsub");
        var bsub = sim.at("x").getChild("bsub");
        cleaner.unload(t);
        sim.unlist(t);

        var marks = precedence.begin("T");
        var again = sim.plugin("T");
        again.raw("x");
        precedence.apply(marks, again);

        var now = sim.at("x");
        assertTrue(ownedBy(again, now.getRequirement()), "the new instance guards its own command again");
        assertTrue(ownedBy(again, now.getCommand()));
        assertSame(bsub, now.getChild("bsub"));
        assertNotNull(now.getChild("sub"));
    }

    @Test
    void aReloadThatDoesNotClaimTheLabelAgainLeavesTheRebuiltNode() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.raw("x");
        b.mergeChild("x", "bsub");
        cleaner.unload(t);
        sim.unlist(t);
        var rebuilt = sim.at("x");

        var marks = precedence.begin("T");
        var again = sim.plugin("T");
        again.raw("other");
        precedence.apply(marks, again);

        assertSame(rebuilt, sim.at("x"));
    }

    @Test
    void aFailedReloadLeavesTheRebuiltNode() {
        var t = sim.plugin("T");
        var b = sim.plugin("B");
        t.raw("x");
        b.mergeChild("x", "bsub");
        cleaner.unload(t);
        sim.unlist(t);
        var rebuilt = sim.at("x");
        var bsub = rebuilt.getChild("bsub");

        var marks = precedence.begin("T");
        var again = sim.plugin("T");
        again.raw("x");
        cleaner.abandonLoad(again, marks);

        assertSame(rebuilt, sim.at("x"));
        assertSame(bsub, sim.at("x").getChild("bsub"));
        assertNull(sim.at("x").getChild("sub"));
    }
}
