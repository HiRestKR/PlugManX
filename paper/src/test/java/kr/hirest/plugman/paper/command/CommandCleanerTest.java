package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.model.Reason;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Removal, pruning, residues and the failed load. Restore order is in {@link CommandRestoreTest}. */
class CommandCleanerTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final NodeOwner owner = new NodeOwner(sim);

    private Set<String> owned(CommandTarget target) {
        var out = new TreeSet<String>();
        for (var child : sim.nms.getRoot().getChildren()) if (owner.classify(child, target).target()) out.add(child.getName());
        return out;
    }

    private static Set<String> labels(CommandCleaner.Result result) {
        return result.removed().stream().map(CommandCleaner.Removed::label).collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void unloadRemovesEveryNodeOfTheTargetAndLeavesAllOthersTheSameObjects() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        sim.vanilla("tp");
        a.bukkit("foo", "f");
        a.api("bar", "br");
        a.raw("baz");
        b.bukkit("bfoo", "bf");
        b.api("bbar", "bbr");
        b.raw("bbaz");
        sim.alias("fooalias", "foo");
        var before = sim.ids();
        var mine = owned(a);
        assertEquals(Set.of("a:foo", "foo", "a:f", "f", "a:bar", "bar", "a:br", "br", "a:baz", "baz"), mine);

        var result = cleaner.unload(a);

        assertEquals(mine, labels(result));
        for (var label : mine) assertNull(sim.at(label), label);
        sim.assertOthersSame(before, mine.toArray(String[]::new));
        assertEquals(List.of(), result.restored());
        assertEquals(0, result.pruned());
        assertEquals(List.of(), result.residues());
        assertEquals(List.of(new CleanCount("commands", 10)), result.counts());
        assertEquals(Set.of(), owned(a));
    }

    @Test
    void theAliasSetOfABrigadierCommandGoesWholeEvenForNamesNobodyListed() {
        var a = sim.plugin("A");
        a.api("bar", "b1", "b2", "b3");
        assertEquals(8, owned(a).size());
        cleaner.unload(a);
        assertEquals(Set.of(), owned(a));
        assertNull(sim.at("b3"));
        assertNull(sim.at("a:b2"));
    }

    @Test
    void aRawRootThatBrigadierMergedForeignChildrenIntoIsReplacedByOneWithoutTheTargetsCode() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.raw("shared2");
        b.mergeChild("shared2", "bchild");
        var root = sim.at("shared2");
        var bchild = root.getChild("bchild");
        var result = cleaner.unload(a);
        // N3 of the re-check: the old root would keep the requirement of the unloaded instance for ever
        var now = sim.at("shared2");
        assertNotSame(root, now);
        assertNull(now.getCommand());
        assertFalse(a.classOwned(now.getRequirement()));
        assertSame(bchild, now.getChild("bchild"));
        assertEquals(List.of(), result.residues());
    }

    @Test
    void aMixedTreeKeepsItsRootAndLosesOnlyTheTargetsChild() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.raw("shared");
        a.mergeChild("shared", "extra");
        var shared = sim.at("shared");
        var bsub = shared.getChild("sub");
        assertNotNull(shared.getChild("extra"));

        var result = cleaner.unload(a);

        assertSame(shared, sim.at("shared"));
        assertNull(shared.getChild("extra"));
        assertSame(bsub, shared.getChild("sub"));
        assertEquals(1, result.pruned());
        assertEquals(Set.of(), labels(result));
        assertEquals(List.of(new CleanCount("command-children", 1)), result.counts());
    }

    @Test
    void childrenAreNotPrunedWhileAClientTreeIsBuiltAndAreOnTheRetry() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        b.raw("shared");
        a.mergeChild("shared", "extra");
        sim.builds = true;

        var first = cleaner.unload(a);
        assertTrue(first.prunePending());
        assertEquals(0, first.pruned());
        assertNotNull(sim.at("shared").getChild("extra"));

        sim.builds = false;
        var retry = cleaner.pruneChildren(a);
        assertFalse(retry.prunePending());
        assertEquals(1, retry.pruned());
        assertNull(sim.at("shared").getChild("extra"));
    }

    @Test
    void aBuildInFlightWithNothingToPruneLeavesNothingPendingAndStillReportsRedirects() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.raw("baz");
        b.rawRedirectOwn("fr", sim.at("baz"));
        sim.builds = true;
        var result = cleaner.unload(a);
        assertFalse(result.prunePending());
        assertEquals(List.of("fr"), result.residues().stream().map(r -> r.args().getFirst()).toList());
        assertNull(sim.at("baz"));
    }

    @Test
    void theCountsNameTheCleanKeysOfTheCatalogueAndCountDroppedLedgerEntries() {
        var a = sim.plugin("A");
        var vanilla = sim.vanilla("tp");
        a.api("tp");
        sim.ledger.record(new CommandLedger.Displacement(a.meta, "tp", sim.at("tp"), vanilla, null, sim.nms));
        var result = cleaner.unload(a);
        assertEquals(List.of(new CleanCount("commands", 2), new CleanCount("command-labels", 1), new CleanCount("command-ledger", 1)),
            result.counts());
        for (var count : result.counts()) assertTrue(kr.hirest.plugman.core.model.MessageKey.byPath("clean." + count.what()).isPresent(), count.what());
    }

    @Test
    void aNodeOfAnotherPluginThatRedirectsIntoARemovedNodeIsReported() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        a.raw("baz");
        b.rawRedirectOwn("fr", sim.at("baz"));
        var frozen = sim.at("fr");

        var result = cleaner.unload(a);

        assertSame(frozen, sim.at("fr"));
        assertEquals(List.of(List.of("fr", "B")), result.residues().stream().map(r -> r.args()).toList());
        assertEquals(MessageKey.RESIDUE_COMMAND_REDIRECT, result.residues().getFirst().key());
    }

    @Test
    void aCommandsYmlAliasStaysTheSameObjectWhenItsTargetLeaves() {
        var a = sim.plugin("A");
        a.bukkit("foo");
        sim.alias("fooalias", "foo");
        var alias = sim.at("fooalias");
        cleaner.unload(a);
        assertSame(alias, sim.at("fooalias"));
        assertEquals("alias", sim.who("fooalias"));
    }

    @Test
    void aFailedLoadRemovesWhatTheTargetAddedAndPutsMarkedNodesBackAsTheSameObjects() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var tp = sim.vanilla("tp");
        b.bukkit("bfoo");
        a.api("early");
        var marks = CommandMarks.take(sim);
        var before = sim.ids();

        // the half finished load: new labels, a vanilla label overridden, a label of another plugin taken
        var t = sim.plugin("T");
        t.api("tp");
        t.api("fresh", "fr");
        t.take("bfoo");
        sim.ledger.record(new CommandLedger.Displacement(t.meta, "tp", sim.at("tp"), tp, null, sim.nms));
        assertEquals("T", sim.who("tp"));
        assertEquals("T", sim.who("bfoo"));

        var result = cleaner.abandonLoad(t, marks);

        assertSame(tp, sim.at("tp"));
        assertEquals("B", sim.who("bfoo"));
        assertNull(sim.at("fresh"));
        assertNull(sim.at("t:fresh"));
        assertNull(sim.at("fr"));
        sim.assertOthersSame(before);
        assertEquals(Set.of("bfoo", "tp"), Set.copyOf(result.restored()));
        assertEquals(List.of(), sim.ledger.of(t.meta));
        assertEquals(Set.of(), owned(t));
    }

    @Test
    void aStaleMarkSetDoesNotWriteIntoANewDispatcher() {
        sim.vanilla("tp");
        var marks = CommandMarks.take(sim);
        var other = new Sim();
        var theirs = other.vanilla("tp");
        other.nms.getRoot().removeCommand("tp");
        assertEquals(List.of(), marks.putBack(other));
        assertNull(other.at("tp"));
        assertNotNull(theirs);
    }

    // ---- one broken node

    /** A node that only the ledger keeps and that redirects into the target's; nothing is at its label. */
    private void outsideRedirect(Sim.Sp target) {
        var holder = sim.plugin("Holder");
        var outside = com.mojang.brigadier.builder.LiteralArgumentBuilder.<CommandSourceStack>literal("out").redirect(sim.at("own")).build();
        sim.ledger.record(new CommandLedger.Displacement(holder.meta, "out", sim.at("own"), outside, null, sim.dispatcher()));
        assertNull(sim.at("out"));
    }

    @Test
    void anUnloadSurvivesANodeOutsideOfTheTreeThatRedirectsIntoARemovedOne() {
        var other = sim.plugin("B");
        other.raw("heal");
        var t = sim.plugin("T");
        t.raw("own");
        t.take("heal");
        outsideRedirect(t);
        var result = cleaner.unload(t);
        assertNull(sim.at("own"));
        assertEquals("B", sim.who("heal"), "the labels are restored after the pruning");
        assertEquals(List.of(Reason.of(MessageKey.RESIDUE_COMMAND_REDIRECT, "out", "-")), result.residues());
    }

    @Test
    void anUndoSurvivesANodeOutsideOfTheTreeThatRedirectsIntoARemovedOne() {
        var vanilla = sim.vanilla("tp");
        var marks = CommandMarks.take(sim);
        var t = sim.plugin("T");
        t.raw("own");
        t.take("tp");
        outsideRedirect(t);
        var result = cleaner.abandonLoad(t, marks);
        assertNull(sim.at("own"));
        assertSame(vanilla, sim.at("tp"), "the marked nodes come back after the pruning");
        assertEquals(List.of(Reason.of(MessageKey.RESIDUE_COMMAND_REDIRECT, "out", "-")), result.residues());
    }

    /** A command of somebody else that throws when it is asked whose it is. */
    private static final class Broken extends org.bukkit.command.Command implements org.bukkit.command.PluginIdentifiableCommand {
        Broken() {
            super("broken");
        }

        @Override
        public boolean execute(org.bukkit.command.CommandSender sender, String label, String[] args) {
            return false;
        }

        @Override
        public org.bukkit.plugin.Plugin getPlugin() {
            throw new NoClassDefFoundError("gone");
        }
    }

    @Test
    void aCommandThatThrowsWhenAskedForItsPluginStopsNothing() {
        var b = sim.plugin("B");
        b.raw("heal");
        var t = sim.plugin("T");
        t.raw("own");
        t.take("heal");
        sim.map.put("broken", new Broken());
        sim.map.put("x:heal", new Broken());
        var unreadable = List.of(Reason.of(MessageKey.RESIDUE_STEP_FAILED, "/broken", "gone"), Reason.of(MessageKey.RESIDUE_STEP_FAILED, "/x:heal", "gone"));
        assertEquals(unreadable, cleaner.unload(t).residues(), "each is named once, also the twin that the restore asked");
        sim.unlist(t);
        assertNull(sim.at("own"));
        assertEquals("B", sim.who("heal"));
        assertNotNull(sim.at("broken"));
        var marks = new CommandPrecedence(sim, sim.ledger).begin("T");
        var again = sim.plugin("T");
        again.raw("own");
        assertEquals(unreadable, cleaner.abandonLoad(again, marks).residues());
        assertNull(sim.at("own"));
        new CommandPrecedence(sim, sim.ledger).settle();
    }

    /** A node of a class of its own that throws when its subtree is looked at. */
    private static final class Bomb extends com.mojang.brigadier.tree.LiteralCommandNode<CommandSourceStack> {
        Bomb(String name) {
            super(name, null, source -> true, null, null, false);
        }

        @Override
        public java.util.Collection<CommandNode<CommandSourceStack>> getChildren() {
            throw new IllegalStateException("bomb");
        }
    }

    @Test
    void aNodeThatThrowsIsLeftAndNamedAndTheOthersAreCleaned() {
        var t = sim.plugin("T");
        t.raw("a");
        sim.root().addChild(new Bomb("bomb"));
        t.raw("z");
        var result = cleaner.unload(t);
        for (var label : List.of("a", "t:a", "z", "t:z")) assertNull(sim.at(label), label);
        assertNotNull(sim.at("bomb"));
        assertTrue(result.residues().stream().anyMatch(residue -> residue.key() == MessageKey.RESIDUE_STEP_FAILED && residue.args().contains("/bomb")), result.residues().toString());
    }

    @Test
    void aBombBelowAnApiRootStopsNeitherTheRedirectsNorTheRest() {
        var t = sim.plugin("T");
        t.api("own");
        sim.at("own").addChild(new Bomb("bomb"));
        t.raw("z");
        sim.root().addChild(com.mojang.brigadier.builder.LiteralArgumentBuilder.<CommandSourceStack>literal("short").redirect(sim.at("z").getChild("sub")).build());
        sim.root().addChild(com.mojang.brigadier.builder.LiteralArgumentBuilder.<CommandSourceStack>literal("to").redirect(sim.vanilla("tp")).build());
        cleaner.unload(t);
        for (var label : List.of("own", "t:own", "z", "t:z", "short")) assertNull(sim.at(label), label);
        assertNotNull(sim.at("to"));
    }

    @Test
    void aTwinThatThrowsIsNamedAndTheOthersAreCandidates() {
        var b = sim.plugin("B");
        b.raw("heal");
        var t = sim.plugin("T");
        t.take("heal");
        sim.root().addChild(new Bomb("x:heal"));
        var result = cleaner.unload(t);
        assertEquals("B", sim.who("heal"));
        assertEquals(List.of(Reason.of(MessageKey.RESIDUE_STEP_FAILED, "/x:heal", "bomb")), result.residues());
    }

    @Test
    void aBombInTheTreeStopsNoLoad() {
        var other = sim.plugin("Other");
        other.raw("kept");
        sim.root().addChild(new Bomb("bomb"));
        var vanilla = sim.vanilla("tp");
        var precedence = new CommandPrecedence(sim, sim.ledger);
        var phases = new BegunCommands(sim, sim.ledger, precedence);
        var t = sim.plugin("T");
        var begun = phases.pause(precedence.begin("T"), t);
        t.api("x");
        t.mergeCommand("tp");
        var marks = phases.resume(begun, t).marks();
        t.raw("y");
        precedence.apply(marks, t);
        assertEquals("T", sim.who("x"));
        assertEquals("T", sim.who("y"));
        cleaner.unload(t).close();
        var failed = precedence.begin("T");
        t.raw("z");
        t.mergeCommand("kept");
        cleaner.abandonLoad(t, failed).close();
        assertNull(sim.at("z"));
        assertEquals("Other", sim.who("kept"));
        assertSame(vanilla, sim.at("tp"));
    }
}
