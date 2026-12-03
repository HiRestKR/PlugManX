package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import kr.hirest.plugman.core.model.MessageKey;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings 1, 2, 4, 5, 6 and 7 of the L3 review: who owns a node, and what a merge or a redirect leaves behind. */
class ReviewOwnershipTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);
    private final NodeOwner owner = new NodeOwner(sim);

    private static boolean ownedBy(Sim.Sp plugin, Object code) {
        return code != null && plugin.classOwned(code);
    }

    private NodeOwner.Info info(String label, CommandTarget target) {
        return owner.classify(sim.at(label), target);
    }

    // ---- finding 1: a merge into the root of another plugin

    @Test
    void aCommandThatAMergeWroteOverAnotherPluginsRootIsWrittenBackWhenTheLoadIsApplied() {
        var b = sim.plugin("B");
        b.raw("heal");
        var original = sim.at("heal");
        var bCommand = original.getCommand();
        var bSub = original.getChild("sub");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeCommand("heal");
        assertTrue(ownedBy(t, original.getCommand()), "the merge happened");

        precedence.apply(marks, t);

        assertSame(original, sim.at("heal"));
        assertSame(bCommand, original.getCommand());
        assertSame(bSub, original.getChild("sub"));
    }

    @Test
    void aVanillaChildThatAMergeWroteOverGetsItsCommandBackAndItsTwinStaysWhole() {
        var vanilla = sim.vanillaWithChild("tp", "x");
        var child = vanilla.getChild("x");
        var vanillaCommand = child.getCommand();
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeChild("tp", "x");
        assertTrue(ownedBy(t, child.getCommand()), "the merge happened");

        precedence.apply(marks, t);

        assertSame(child, sim.at("tp").getChild("x"));
        assertSame(vanillaCommand, child.getCommand());
        assertSame(child, sim.at("minecraft:tp").getChild("x"));
    }

    @Test
    void aFailedLoadWritesTheOverwrittenCommandBackToo() {
        var b = sim.plugin("B");
        b.raw("heal");
        var original = sim.at("heal");
        var bCommand = original.getCommand();
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.mergeCommand("heal");

        cleaner.abandonLoad(t, marks);

        assertSame(original, sim.at("heal"));
        assertSame(bCommand, original.getCommand());
    }

    @Test
    void aForeignRootWhoseCommandTheTargetOverwroteGetsTheCommandOfItsOwnersTwinBackOnUnload() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.raw("heal");
        var original = sim.at("heal");
        var bSub = original.getChild("sub");
        var bCommand = sim.at("b:heal").getCommand();
        t.mergeCommand("heal");
        assertTrue(ownedBy(t, original.getCommand()));

        var result = cleaner.unload(t);

        // N4 of the re-check: the owner's namespaced twin still holds the command, so nothing is lost and nothing reported
        assertSame(original, sim.at("heal"));
        assertSame(bCommand, original.getCommand());
        assertSame(bSub, original.getChild("sub"));
        assertEquals(List.of(), result.residues());
    }

    @Test
    void aForeignRootWithoutATwinLosesTheOverwrittenCommandOnUnloadAndIsReported() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.take("heal");
        var original = sim.at("heal");
        var bSub = original.getChild("sub");
        t.mergeCommand("heal");

        var result = cleaner.unload(t);

        assertSame(original, sim.at("heal"));
        assertNull(original.getCommand());
        assertSame(bSub, original.getChild("sub"));
        assertEquals(List.of("heal", "B"), result.residues().stream().filter(r -> r.key() == MessageKey.RESIDUE_COMMAND_OVERWRITTEN)
            .map(r -> r.args()).findFirst().orElseThrow());
    }

    @Test
    void aForeignChildWhoseCommandTheTargetOverwroteKeepsItsOwnSubtreeAndLosesTheCommand() {
        var vanilla = sim.vanilla("tp");
        var t = sim.plugin("T");
        // a vanilla child with its own child, then the target writes its command onto the child
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("tp")
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("x").executes(c -> 1)
                .then(LiteralArgumentBuilder.<CommandSourceStack>literal("deep").executes(c -> 1))).build());
        var child = vanilla.getChild("x");
        var deep = child.getChild("deep");
        t.mergeChild("tp", "x");
        assertTrue(ownedBy(t, child.getCommand()));

        cleaner.unload(t);

        assertSame(child, sim.at("tp").getChild("x"));
        assertNull(child.getCommand());
        assertSame(deep, child.getChild("deep"));
    }

    // ---- finding 7: redirect aliases and modifiers of the target

    @Test
    void aRedirectAliasOfTheTargetGoesWithItsTargetAndTheNextInstanceGetsAFreshOne() {
        var t = sim.plugin("T");
        t.raw("heal");
        var node = sim.at("heal");
        t.rawRedirect("ta", node);
        assertEquals(NodeOwner.Relation.TARGET, info("ta", t).relation());

        var result = cleaner.unload(t);
        sim.unlist(t);

        assertNull(sim.at("ta"));
        assertNull(sim.at("heal"));
        assertEquals(List.of(), result.residues());
        var t2 = sim.plugin("T");
        t2.raw("heal");
        t2.rawRedirect("ta", sim.at("heal"));
        assertSame(sim.at("heal"), sim.at("ta").getRedirect());
        assertNotNull(sim.at("heal"));
    }

    @Test
    void aChainOfCodeLessRedirectsEndsWithTheTargetEvenWhenTheOuterOneComesFirstInTheTree() {
        var t = sim.plugin("T");
        t.raw("real");
        t.rawRedirect("ta", sim.at("real"));
        t.rawRedirect("tb", sim.at("ta"));
        var inner = sim.at("ta");
        sim.nms.getRoot().removeCommand("ta");
        sim.nms.getRoot().addChild(inner);
        assertEquals("tb", sim.nms.getRoot().getChildren().stream().map(n -> n.getName()).filter(n -> n.equals("tb") || n.equals("ta")).findFirst().orElseThrow());
        cleaner.unload(t);
        assertNull(sim.at("tb"));
        assertNull(sim.at("ta"));
    }

    @Test
    void aForkWithOnlyARedirectModifierOfTheTargetIsTheTargets() {
        var t = sim.plugin("T");
        sim.vanilla("tp");
        t.rawFork("tf", sim.at("tp"));
        assertEquals(NodeOwner.Relation.TARGET, info("tf", t).relation());
        cleaner.unload(t);
        assertNull(sim.at("tf"));
        assertNotNull(sim.at("tp"));
    }

    @Test
    void aRedirectToAForeignNodeIsNeverRemovedWithTheTarget() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.raw("heal");
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("toheal").redirect(sim.at("heal")).build());
        var alias = sim.at("toheal");
        cleaner.unload(t);
        assertSame(alias, sim.at("toheal"));
    }

    // ---- finding 2: library loaders

    @Test
    void aLiveLibraryClassBukkitCommandIsOwnedByItsPluginNotByTheServer() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.libraryBukkit("lib");
        var result = info("lib", t);
        assertEquals(NodeOwner.Relation.OTHER, result.relation());
        assertSame(b.plugin, result.owner());
    }

    @Test
    void aFreshLoadNeverTakesTheLabelOfALivePluginWhoseCodeIsInALibrary() {
        var b = sim.plugin("B");
        b.libraryBukkit("lib");
        var node = sim.at("lib");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("lib");
        var outcome = precedence.apply(marks, t);
        assertSame(node, sim.at("lib"));
        assertEquals(List.of("lib"), outcome.yielded());
        assertEquals(List.of(), outcome.overridden());
    }

    @Test
    void aRawNodeMadeOfLibraryLambdasHasItsPluginAsOwner() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.libraryRaw("rl");
        var result = info("rl", t);
        assertEquals(NodeOwner.Relation.OTHER, result.relation());
        assertSame(b.plugin, result.owner());
    }

    // ---- finding 4: the API meta wins over a Bukkit command object that it runs

    @Test
    void anApiNodeThatRunsAnotherPluginsBukkitCommandBelongsToTheApiPlugin() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.bukkit("bcmd");
        t.apiExecuting("tcmd", sim.at("bcmd").getCommand());
        assertEquals(NodeOwner.Relation.TARGET, info("tcmd", t).relation());
        assertEquals(NodeOwner.Relation.OTHER, info("tcmd", b).relation());
        cleaner.unload(t);
        assertNull(sim.at("tcmd"));
        assertEquals("B", sim.who("bcmd"));
    }

    // ---- finding 5: prune before restore, rank by the root's own code

    @Test
    void aTwinThatTheTargetMergedAChildIntoIsStillRestoredAndTheChildIsPruned() {
        sim.vanilla("tp");
        var t = sim.plugin("T");
        t.take("tp");
        t.mergeChild("minecraft:tp", "x");
        assertNotNull(sim.at("minecraft:tp").getChild("x"));

        cleaner.unload(t);

        assertEquals("vanilla", sim.who("tp"));
        assertNull(sim.at("minecraft:tp").getChild("x"));
        assertNull(sim.at("tp").getChild("x"), "the copy shares the children of its twin, so the child must be gone before it is made");
    }

    @Test
    void aVanillaTreeWithAChildOfAnotherPluginIsStillVanillaAndALoadOverridesIt() {
        var c = sim.plugin("C");
        var vanilla = sim.vanilla("tp");
        c.mergeChild("tp", "cx");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("tp");
        var outcome = precedence.apply(marks, t);
        assertEquals(List.of("tp"), outcome.overridden());
        assertEquals(List.of(), outcome.yielded());
        assertSame(vanilla, sim.ledger.find(t.meta, "tp").orElseThrow().displaced());
    }

    @Test
    void aVanillaTwinWithAChildOfAnotherPluginRanksBelowARealPluginTwin() {
        var c = sim.plugin("C");
        var q = sim.plugin("Q");
        var t = sim.plugin("T");
        sim.vanilla("tp");
        c.mergeChild("minecraft:tp", "cx");
        q.bukkit("tp");
        t.take("tp");
        cleaner.unload(t);
        assertEquals("Q", sim.who("tp"));
    }

    // ---- finding 6: roots with their own code or a redirect

    @Test
    void aRedirectOnlyVanillaRootWithAChildTheTargetMergedStaysAndLosesTheChild() {
        sim.vanilla("msg");
        sim.nms.getRoot().addChild(LiteralArgumentBuilder.<CommandSourceStack>literal("tell").redirect(sim.at("msg")).build());
        var tell = sim.at("tell");
        var t = sim.plugin("T");
        t.mergeChild("tell", "x");
        assertNotNull(tell.getChild("x"));

        cleaner.unload(t);

        assertSame(tell, sim.at("tell"));
        assertNull(tell.getChild("x"));
        assertSame(sim.at("msg"), tell.getRedirect());
    }

    @Test
    void aRootWithAnotherPluginsRequirementAndNoCommandIsNotRemovedBecauseOfOneMergedChild() {
        var c = sim.plugin("C");
        var t = sim.plugin("T");
        c.rawContainer("croot");
        var croot = sim.at("croot");
        t.mergeChild("croot", "x");
        assertEquals(NodeOwner.Relation.MIXED, info("croot", t).relation());
        cleaner.unload(t);
        assertSame(croot, sim.at("croot"));
        assertNull(croot.getChild("x"));
    }
}
