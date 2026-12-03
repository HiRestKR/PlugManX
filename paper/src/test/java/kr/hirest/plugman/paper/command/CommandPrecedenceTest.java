package kr.hirest.plugman.paper.command;

import kr.hirest.plugman.core.model.CleanCount;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract rule 11 and the reload rule: a fresh load never takes a label of another live plugin; within one operation a
 * reload (or the rollback of one) gives the plugin exactly the labels it had before.
 */
class CommandPrecedenceTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);

    private void newOperation() {
        sim.ledger.endOperation();
        sim.ledger.beginOperation();
    }

    // ---- the most important rule: a reload takes back what a twin would win

    @Test
    void aReloadTakesBackALabelThatAnApiTwinWouldWinAndItsAliasRegisters() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal", "ha");
        var twin = sim.at("b:heal");
        assertEquals("T", sim.who("heal"));

        var unloaded = cleaner.unload(t);
        sim.unlist(t);
        assertEquals(List.of("heal"), unloaded.restored());
        assertEquals("B", sim.who("heal"));

        var marks = precedence.begin("T");
        assertNull(sim.at("heal"));
        var t2 = sim.plugin("T");
        t2.api("heal", "ha");
        var outcome = precedence.apply(marks, t2);

        assertEquals("T", sim.who("heal"));
        assertEquals("T", sim.who("ha"));
        assertEquals("T", sim.who("t:ha"));
        assertEquals(List.of("heal"), outcome.kept());
        assertEquals(List.of(), outcome.yielded());
        assertEquals(List.of(), outcome.displaced());
        assertTrue(sim.ledger.find(t2.meta, "heal").isEmpty(), "a copy is never recorded as displaced");
        assertSame(twin, sim.at("b:heal"));

        // a plain unload restores it again, from the twin the ledger names
        assertEquals(List.of("heal"), cleaner.unload(t2).restored());
        assertEquals("B", sim.who("heal"));
    }

    @Test
    void aReloadTakesBackALabelThatABukkitTwinWouldWinAndItsAliasRegisters() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.bukkit("heal", "ha");
        b.bukkit("heal");
        assertEquals("T", sim.who("heal"));
        assertEquals("B", sim.who("b:heal"));
        var twin = sim.at("b:heal");

        cleaner.unload(t);
        sim.unlist(t);
        assertEquals("B", sim.who("heal"));

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.bukkit("heal", "ha");
        var outcome = precedence.apply(marks, t2);

        assertEquals("T", sim.who("heal"));
        assertEquals("T", sim.who("ha"));
        assertEquals(List.of("heal"), outcome.kept());
        assertTrue(sim.ledger.find(t2.meta, "heal").isEmpty());
        assertEquals(List.of("heal"), cleaner.unload(t2).restored());
        assertEquals("B", sim.who("heal"));
    }

    @Test
    void aFreshLoadOfTheSamePluginInALaterOperationLeavesTheLabelToTheOtherPlugin() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal");
        cleaner.unload(t);
        sim.unlist(t);
        var copy = sim.at("heal");
        newOperation();

        var marks = precedence.begin("T");
        assertSame(copy, sim.at("heal"));
        var t2 = sim.plugin("T");
        t2.api("heal", "ha");
        var outcome = precedence.apply(marks, t2);

        assertSame(copy, sim.at("heal"));
        assertEquals("B", sim.who("heal"));
        assertEquals("T", sim.who("t:heal"));
        assertEquals("T", sim.who("ha"));
        assertEquals(List.of("heal"), outcome.yielded());
        assertEquals(List.of(new CleanCount("displaced-labels", 1)), outcome.displaced());
        assertEquals(List.of(), outcome.kept());
        assertTrue(sim.ledger.find(t2.meta, "heal").isEmpty());
    }

    @Test
    void aFreshLoadOfABukkitCommandThatTheServerLetThroughIsPutBackToo() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.bukkit("heal");
        b.bukkit("heal");
        cleaner.unload(t);
        sim.unlist(t);
        var copy = sim.at("heal");
        newOperation();

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.bukkit("heal");
        assertEquals("T", sim.who("heal"));
        var outcome = precedence.apply(marks, t2);

        assertSame(copy, sim.at("heal"));
        assertEquals("B", sim.who("heal"));
        assertEquals(List.of("heal"), outcome.yielded());
    }

    @Test
    void shadowedLabelsStayShadowedInAReloadEvenWhenOnlyTheServerHoldsThem() {
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("v");
        sim.nms.getRoot().addChild(t.rawLiteral("t:v"));
        var unloaded = cleaner.unload(t);
        sim.unlist(t);
        assertEquals(java.util.Set.of("v"), unloaded.snapshot().shadowed());

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.api("v");
        var outcome = precedence.apply(marks, t2);

        assertSame(vanilla, sim.at("v"));
        assertEquals(List.of("v"), outcome.yielded());
        assertEquals("T", sim.who("t:v"));
    }

    @Test
    void aFreshLoadOverridesAVanillaLabelAndTheLedgerGivesItBackOnUnload() {
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("tp");
        var marks = precedence.begin("T");
        t.api("tp");
        var outcome = precedence.apply(marks, t);
        assertEquals("T", sim.who("tp"));
        assertEquals(List.of("tp"), outcome.overridden());
        assertEquals(List.of(), outcome.yielded());
        assertSame(vanilla, sim.ledger.find(t.meta, "tp").orElseThrow().displaced());

        assertEquals(List.of("tp"), cleaner.unload(t).restored());
        assertSame(vanilla, sim.at("tp"));
    }

    @Test
    void aNodeWhoseOwnerIsGoneIsNeverTakenByAFreshLoad() {
        var x = sim.plugin("X");
        x.api("ghost");
        var ghost = sim.at("ghost");
        sim.unlist(x);
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("ghost");
        var outcome = precedence.apply(marks, t);
        assertSame(ghost, sim.at("ghost"));
        assertEquals(List.of("ghost"), outcome.yielded());
        assertEquals(List.of(), outcome.overridden());
    }

    @Test
    void labelsTheNewVersionAddsFollowRule11InAReload() {
        var x = sim.plugin("X");
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("tp");
        x.api("shared");
        t.api("old");
        cleaner.unload(t);
        sim.unlist(t);
        var shared = sim.at("shared");

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.api("old");
        t2.api("extra");
        t2.api("shared");
        t2.api("tp");
        var outcome = precedence.apply(marks, t2);

        assertSame(shared, sim.at("shared"));
        assertEquals("T", sim.who("extra"));
        assertEquals("T", sim.who("tp"));
        assertEquals("T", sim.who("old"));
        assertEquals(List.of("shared"), outcome.yielded());
        assertEquals(List.of("tp"), outcome.overridden());
        assertSame(vanilla, sim.ledger.find(t2.meta, "tp").orElseThrow().displaced());
    }

    @Test
    void aRestoredApiAliasCopyDoesNotBlockTheNewInstancesAliasBecauseTheCopyIsWithdrawn() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.api("heal", "ha");
        b.api("bheal", "ha");
        assertEquals("T", sim.who("ha"));
        assertEquals("B", sim.who("b:ha"));
        assertEquals(List.of("ha"), cleaner.unload(t).restored());
        sim.unlist(t);
        assertEquals("B", sim.who("ha"));

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.api("heal", "ha");
        var outcome = precedence.apply(marks, t2);

        assertEquals("T", sim.who("ha"));
        assertEquals("T", sim.who("heal"));
        assertEquals(List.of("ha"), outcome.kept());
    }

    @Test
    void aRestoredBukkitAliasCopyDoesNotBlockTheNewInstancesAliasBecauseTheCopyIsWithdrawn() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        t.bukkit("heal", "ha");
        b.bukkit("bheal", "ha");
        assertEquals("T", sim.who("ha"));
        assertEquals(List.of("ha"), cleaner.unload(t).restored());
        sim.unlist(t);
        assertEquals("B", sim.who("ha"));

        var marks = precedence.begin("T");
        var t2 = sim.plugin("T");
        t2.bukkit("heal", "ha");
        var outcome = precedence.apply(marks, t2);

        assertEquals("T", sim.who("ha"));
        assertEquals(List.of("ha"), outcome.kept());
    }

    @Test
    void aSnapshotDoesNotSurviveItsOperation() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal");
        cleaner.unload(t);
        sim.unlist(t);
        assertTrue(sim.ledger.recall("T").isPresent());
        sim.ledger.endOperation();
        assertTrue(sim.ledger.recall("T").isEmpty());
        var copy = sim.at("heal");
        var marks = precedence.begin("T");
        assertSame(copy, sim.at("heal"));
        var t2 = sim.plugin("T");
        t2.api("heal");
        assertEquals(List.of("heal"), precedence.apply(marks, t2).yielded());
    }

    // ---- a bundle: two members of one operation on one label

    /** Unload dependents first, load dependencies first, as the operations do. */
    private void reloadBundle(Sim.Sp base, Sim.Sp addon, java.util.function.Consumer<Sim.Sp> loadBase,
                              java.util.function.Consumer<Sim.Sp> loadAddon, Sim.Sp[] fresh) {
        cleaner.unload(addon);
        sim.unlist(addon);
        cleaner.unload(base);
        sim.unlist(base);
        var baseMarks = precedence.begin("Base");
        var base2 = sim.plugin("Base");
        loadBase.accept(base2);
        precedence.apply(baseMarks, base2);
        var addonMarks = precedence.begin("Addon");
        var addon2 = sim.plugin("Addon");
        loadAddon.accept(addon2);
        var outcome = precedence.apply(addonMarks, addon2);
        fresh[0] = base2;
        fresh[1] = addon2;
        lastOutcome = outcome;
    }

    private CommandPrecedence.Outcome lastOutcome;

    @Test
    void inABundleReloadTheMemberThatHeldTheLabelGetsItBackWhateverTheOtherOneLoadedMeanwhileApi() {
        var base = sim.plugin("Base");
        var addon = sim.plugin("Addon");
        base.api("heal");
        addon.api("heal");
        assertEquals("Addon", sim.who("heal"));
        var fresh = new Sim.Sp[2];

        reloadBundle(base, addon, p -> p.api("heal"), p -> p.api("heal"), fresh);

        assertEquals("Addon", sim.who("heal"));
        assertEquals("Base", sim.who("base:heal"));
        assertEquals("Addon", sim.who("addon:heal"));
        assertEquals(List.of("heal"), lastOutcome.kept());
        assertEquals(List.of(), lastOutcome.yielded());
        assertTrue(sim.ledger.find(fresh[1].meta, "heal").isEmpty());
        assertEquals(List.of("heal"), cleaner.unload(fresh[1]).restored());
        assertEquals("Base", sim.who("heal"));
    }

    @Test
    void inABundleReloadTheMemberThatHeldTheLabelGetsItBackWhateverTheOtherOneLoadedMeanwhileBukkit() {
        var addon = sim.plugin("Addon");
        var base = sim.plugin("Base");
        addon.bukkit("heal");
        base.bukkit("heal");
        assertEquals("Addon", sim.who("heal"));
        var fresh = new Sim.Sp[2];

        reloadBundle(base, addon, p -> p.bukkit("heal"), p -> p.bukkit("heal"), fresh);

        assertEquals("Addon", sim.who("heal"));
        assertEquals("Base", sim.who("base:heal"));
        assertEquals(List.of("heal"), lastOutcome.kept());
    }

    @Test
    void inABundleReloadTheMemberThatWasShadowedStaysShadowed() {
        var addon = sim.plugin("Addon");
        var base = sim.plugin("Base");
        addon.api("heal");
        base.api("heal");
        assertEquals("Base", sim.who("heal"));
        var fresh = new Sim.Sp[2];

        reloadBundle(base, addon, p -> p.api("heal"), p -> p.api("heal"), fresh);

        assertEquals("Base", sim.who("heal"));
        assertEquals("Addon", sim.who("addon:heal"));
        assertEquals(List.of("heal"), lastOutcome.yielded());
        assertEquals(List.of(), lastOutcome.kept());
    }

    @Test
    void inABundleReloadALabelTheOtherMemberTookIsReturnedWhenTheNewVersionDoesNotClaimIt() {
        var base = sim.plugin("Base");
        var addon = sim.plugin("Addon");
        base.api("heal");
        addon.api("heal");
        var fresh = new Sim.Sp[2];

        reloadBundle(base, addon, p -> p.api("heal"), p -> p.api("other"), fresh);

        assertEquals("Base", sim.who("heal"));
        assertEquals(List.of("heal"), lastOutcome.restored());
        assertEquals("Addon", sim.who("other"));
    }

    @Test
    void inABundleReloadLoadedInTheOtherOrderTheShadowedMemberStillYields() {
        var base = sim.plugin("Base");
        var addon = sim.plugin("Addon");
        base.api("heal");
        addon.api("heal");
        cleaner.unload(addon);
        sim.unlist(addon);
        cleaner.unload(base);
        sim.unlist(base);

        var addonMarks = precedence.begin("Addon");
        var addon2 = sim.plugin("Addon");
        addon2.api("heal");
        precedence.apply(addonMarks, addon2);
        var node = sim.at("heal");

        var baseMarks = precedence.begin("Base");
        var base2 = sim.plugin("Base");
        base2.api("heal");
        var outcome = precedence.apply(baseMarks, base2);

        assertSame(node, sim.at("heal"));
        assertEquals("Addon", sim.who("heal"));
        assertEquals(List.of("heal"), outcome.yielded());
        assertEquals("Base", sim.who("base:heal"));
    }

    // ---- rollback and withdrawn copies

    @Test
    void aFailedNewVersionLeavesTheCopyAndTheOldJarGetsTheSameLabelsBack() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal", "ha");
        cleaner.unload(t);
        sim.unlist(t);
        var copy = sim.at("heal");

        var marks = precedence.begin("T");
        var broken = sim.plugin("T");
        broken.api("heal");
        broken.api("half");
        cleaner.abandonLoad(broken, marks);
        sim.unlist(broken);
        assertSame(copy, sim.at("heal"));
        assertNull(sim.at("half"));

        var again = precedence.begin("T");
        var old = sim.plugin("T");
        old.api("heal", "ha");
        var outcome = precedence.apply(again, old);
        assertEquals("T", sim.who("heal"));
        assertEquals("T", sim.who("ha"));
        assertEquals(List.of("heal"), outcome.kept());
    }

    @Test
    void aRollbackAfterASuccessfulNewVersionAlsoGivesTheOldJarItsLabels() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal");
        cleaner.unload(t);
        sim.unlist(t);

        var marks = precedence.begin("T");
        var fresh = sim.plugin("T");
        fresh.api("heal");
        fresh.api("added");
        assertEquals(List.of("heal"), precedence.apply(marks, fresh).kept());

        cleaner.unload(fresh);
        sim.unlist(fresh);
        assertEquals("B", sim.who("heal"));
        assertNull(sim.at("added"));

        var back = precedence.begin("T");
        var old = sim.plugin("T");
        old.api("heal");
        assertEquals(List.of("heal"), precedence.apply(back, old).kept());
        assertEquals("T", sim.who("heal"));
    }

    @Test
    void labelsThePluginDidNotClaimAgainGetTheirRestoreBack() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        b.api("old");
        t.api("heal");
        t.api("old");
        cleaner.unload(t);
        sim.unlist(t);

        var marks = precedence.begin("T");
        assertNull(sim.at("old"));
        var t2 = sim.plugin("T");
        t2.api("heal");
        var outcome = precedence.apply(marks, t2);

        assertEquals(List.of("old"), outcome.restored());
        assertEquals("B", sim.who("old"));
        assertEquals("T", sim.who("heal"));
        assertSame(sim.at("old"), sim.ledger.recall("T").orElseThrow().restored().get("old").node());
    }

    @Test
    void anOriginalServerNodeIsWithdrawnAndRecordedAgainOrReturnedWhenUnclaimed() {
        var t = sim.plugin("T");
        var vanilla = sim.vanilla("tp");
        var first = precedence.begin("T");
        t.api("tp");
        precedence.apply(first, t);
        newOperation();
        cleaner.unload(t);
        sim.unlist(t);
        assertSame(vanilla, sim.at("tp"));

        var marks = precedence.begin("T");
        assertNull(sim.at("tp"));
        var t2 = sim.plugin("T");
        t2.api("tp");
        assertEquals(List.of("tp"), precedence.apply(marks, t2).kept());
        assertSame(vanilla, sim.ledger.find(t2.meta, "tp").orElseThrow().displaced());
        cleaner.unload(t2);
        sim.unlist(t2);
        assertSame(vanilla, sim.at("tp"));

        // a version that no longer has the command: the original is put back as the same object
        newOperation();
        var t3 = sim.plugin("T");
        var again = precedence.begin("T");
        t3.api("tp");
        precedence.apply(again, t3);
        newOperation();
        cleaner.unload(t3);
        sim.unlist(t3);
        var marks4 = precedence.begin("T");
        var t4 = sim.plugin("T");
        var outcome = precedence.apply(marks4, t4);
        assertEquals(List.of("tp"), outcome.restored());
        assertSame(vanilla, sim.at("tp"));
    }

    // ---- aliases, removed nodes, stale dispatcher

    @Test
    void aCommandsYmlAliasIsNeverTakenAndAliasesWhoseTargetsArriveAreRegistered() {
        var a = sim.plugin("A");
        var x = sim.plugin("X");
        a.bukkit("foo");
        x.bukkit("holder");
        sim.alias("fa", "foo");
        var alias = sim.at("fa");
        sim.aliases.put("hi", new String[]{"greet world"});
        sim.aliases.put("taken", new String[]{"greet"});
        sim.aliases.put("blocked", new String[]{"missing"});
        sim.aliases.put("quiet", new String[]{"foo"});
        x.bukkit("taken");

        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("fa");
        t.bukkit("greet");
        var outcome = precedence.apply(marks, t);

        assertSame(alias, sim.at("fa"));
        assertEquals("alias", sim.who("fa"));
        assertEquals(List.of("fa"), outcome.yielded());
        assertEquals(List.of("hi"), outcome.aliases());
        assertEquals("alias", sim.who("hi"));
        assertEquals("X", sim.who("taken"));
        assertNull(sim.at("blocked"));
        assertNull(sim.at("quiet"));
    }

    @Test
    void aNodeOfAnotherPluginThatTheLoadRemovedIsPutBackAsTheSameObject() {
        var x = sim.plugin("X");
        x.bukkit("x");
        var node = sim.at("x");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        // N9 of the re-check: only a removal by the target's own handlers is known to be the target's doing
        new CommandEvents(sim, sim.ledger, new CommandEvents.Registrar() {
            @Override
            public boolean invalid() {
                return false;
            }

            @Override
            public void setValid() {
            }

            @Override
            public void invalidate() {
            }

            @Override
            public void fire(io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner owner,
                             Class<? extends io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner> ownerClass) {
                sim.map.remove("x");
            }
        }).fire(t.plugin, org.bukkit.plugin.Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, t);
        assertNull(sim.at("x"));
        var outcome = precedence.apply(marks, t);
        assertSame(node, sim.at("x"));
        assertEquals(List.of("x"), outcome.yielded());
    }

    @Test
    void nothingIsDecidedWhenTheDispatcherWasReplacedDuringTheLoad() {
        var other = new Sim();
        var foreign = CommandMarks.take(other);
        var t = sim.plugin("T");
        t.api("tp");
        var outcome = precedence.apply(foreign, t);
        assertEquals(List.of(), outcome.yielded());
        assertEquals(List.of(), outcome.kept());
        assertNotNull(sim.at("tp"));
    }

    @Test
    void aSnapshotMadeForAnotherDispatcherIsNotUsed() {
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        b.api("heal");
        t.api("heal");
        cleaner.unload(t);
        sim.unlist(t);
        var copy = sim.at("heal");
        var twin = sim.at("b:heal");
        sim.ledger.beginOperation();
        sim.ledger.remember(new CommandLedger.Snapshot("T", java.util.Set.of("heal"), java.util.Set.of(),
            java.util.Map.of("heal", new CommandLedger.Restored(copy, false, twin, b.meta)), new Object()));

        var marks = precedence.begin("T");
        assertSame(copy, sim.at("heal"));
        var t2 = sim.plugin("T");
        t2.api("heal");
        assertEquals(List.of("heal"), precedence.apply(marks, t2).yielded());
    }
}
