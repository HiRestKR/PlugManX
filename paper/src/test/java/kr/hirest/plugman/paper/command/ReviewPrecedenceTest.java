package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings 8 to 13 and 18 of the L3 review: data reloads, bundles, ranking, bootstrap tags, commands.yml aliases. */
class ReviewPrecedenceTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);

    /** Records what the events code does to the registrar; the body plays the handlers of the fired owner. */
    private static final class FakeRegistrar implements CommandEvents.Registrar {
        final List<String> calls = new ArrayList<>();
        Runnable handlers = () -> {
        };
        RuntimeException failure;
        boolean invalid;

        @Override
        public boolean invalid() {
            return invalid;
        }

        @Override
        public void setValid() {
            invalid = false;
        }

        @Override
        public void invalidate() {
            invalid = true;
        }

        @Override
        public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass) {
            calls.add("fire");
            handlers.run();
            if (failure != null) throw failure;
        }
    }

    // ---- finding 8: rule 11 survives a data reload

    @Test
    void aDataReloadThatLetsTheLaterPluginTakeTheLabelIsUndoneForAnApiHolder() {
        var b = sim.plugin("B");
        b.api("heal");
        var marks = precedence.begin("A");
        var a = sim.plugin("A");
        a.api("heal");
        assertEquals(List.of("heal"), precedence.apply(marks, a).yielded());
        assertEquals("B", sim.who("heal"));

        sim.replaceDispatcher();
        b.api("heal");
        a.api("heal");
        assertEquals("A", sim.who("heal"), "the server's refire in handler order let A take it");
        var reapplied = precedence.afterDataReload();

        assertEquals("B", sim.who("heal"));
        assertEquals("A", sim.who("a:heal"));
        assertEquals(List.of("heal"), reapplied.labels());
        assertTrue(reapplied.resend(), "the event comes after the server's resend");
    }

    @Test
    void aDataReloadThatLetsAnApiPluginTakeTheLabelOfABukkitHolderIsUndone() {
        var b = sim.plugin("B");
        b.bukkit("heal");
        var marks = precedence.begin("A");
        var a = sim.plugin("A");
        a.api("heal");
        assertEquals(List.of("heal"), precedence.apply(marks, a).yielded());

        sim.replaceDispatcher();
        a.api("heal");
        assertEquals("A", sim.who("heal"));
        var reapplied = precedence.afterDataReload();

        assertEquals("B", sim.who("heal"));
        assertEquals(List.of("heal"), reapplied.labels());
    }

    @Test
    void aDataReloadChangesNothingWhenNobodyYielded() {
        var b = sim.plugin("B");
        b.api("heal");
        sim.replaceDispatcher();
        b.api("heal");
        var reapplied = precedence.afterDataReload();
        assertEquals(List.of(), reapplied.labels());
        assertFalse(reapplied.resend());
        assertEquals("B", sim.who("heal"));
    }

    @Test
    void aYieldIsForgottenWhenThePluginThatYieldedIsUnloaded() {
        var b = sim.plugin("B");
        b.api("heal");
        var marks = precedence.begin("A");
        var a = sim.plugin("A");
        a.api("heal");
        precedence.apply(marks, a);
        cleaner.unload(a);
        sim.unlist(a);
        sim.replaceDispatcher();
        b.api("heal");
        assertEquals(List.of(), precedence.afterDataReload().labels());
        assertEquals("B", sim.who("heal"));
    }

    // ---- finding 13: bootstrap tags

    @Test
    void aBootstrapNodeThatGaveWayIsNoLongerTagged() {
        var b = sim.plugin("B");
        b.api("heal");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.bootstrapApi("heal");
        var node = sim.at("heal");
        assertTrue(sim.ledger.isBootstrap(node));
        precedence.apply(marks, t);
        assertEquals("B", sim.who("heal"));
        assertFalse(sim.ledger.isBootstrap(node));
    }

    @Test
    void nodesThatAThrowingBootstrapFireAddedAreTaggedAnyway() {
        var registrar = new FakeRegistrar();
        var events = new CommandEvents(sim, sim.ledger, registrar);
        var t = sim.plugin("T");
        var marks = CommandMarks.take(sim);
        registrar.handlers = () -> t.api("boot");
        registrar.failure = new IllegalStateException("handler");
        assertThrows(IllegalStateException.class, () -> events.fire((LifecycleEventOwner) t.plugin, Plugin.class,
            CommandEvents.OwnerKind.BOOTSTRAP, marks, t));
        assertTrue(sim.ledger.isBootstrap(sim.at("boot")));
    }

    @Test
    void anUnloadDropsTheTagsOfTheNodesItRemoves() {
        var t = sim.plugin("T");
        t.bootstrapApi("heal");
        var node = sim.at("heal");
        cleaner.unload(t);
        assertFalse(sim.ledger.isBootstrap(node));
    }

    // ---- finding 11: a bundle must not pin a twin chosen while a member was down

    @Test
    void aBundleReloadDoesNotPinTheTwinThatWasBestWhileAMemberWasDown() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var c = sim.plugin("C");
        b.api("heal");
        sim.map.put("c:heal", c.makeBukkit("heal"));
        a.take("heal");
        assertEquals("A", sim.who("heal"));

        cleaner.unload(b);
        sim.unlist(b);
        cleaner.unload(a);
        sim.unlist(a);
        assertEquals("C", sim.who("heal"), "while B is down the Bukkit twin of C is the best one");
        var aMarks = precedence.begin("A");
        var a2 = sim.plugin("A");
        a2.take("heal");
        precedence.apply(aMarks, a2);
        var bMarks = precedence.begin("B");
        var b2 = sim.plugin("B");
        b2.api("heal");
        precedence.apply(bMarks, b2);
        assertEquals("A", sim.who("heal"));

        assertEquals(List.of("heal"), cleaner.unload(a2).restored());
        assertEquals("B", sim.who("heal"), "without the bundle reload B would have been the best twin");
    }

    @Test
    void aLabelThatSitsOnAPlacedCopyAtTheEndOfTheBundleGetsTheBestTwinNow() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var c = sim.plugin("C");
        b.api("heal");
        sim.map.put("c:heal", c.makeBukkit("heal"));
        a.take("heal");
        cleaner.unload(b);
        sim.unlist(b);
        cleaner.unload(a);
        sim.unlist(a);
        assertEquals("C", sim.who("heal"));

        var bMarks = precedence.begin("B");
        var b2 = sim.plugin("B");
        b2.api("heal");
        precedence.apply(bMarks, b2);
        assertEquals("C", sim.who("heal"), "B yields to the temporary copy");
        // A is not loaded again: its load failed
        assertEquals(List.of("heal"), precedence.settle());
        assertEquals("B", sim.who("heal"));
    }

    // ---- finding 9: which twin the server would have chosen

    @Test
    void ofSeveralApiTwinsTheLastRegisteredWinsLikeAtServerStart() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var c = sim.plugin("C");
        a.api("heal");
        b.api("heal");
        c.api("heal");
        assertEquals("C", sim.who("heal"));
        cleaner.unload(c);
        assertEquals("B", sim.who("heal"));
    }

    @Test
    void aPrimaryLabelBeatsAnAliasAmongBukkitTwins() {
        var a = sim.plugin("A");
        var b = sim.plugin("B");
        var t = sim.plugin("T");
        sim.map.put("a:ha", a.makeBukkit("aa", "ha"));
        sim.map.put("b:ha", b.makeBukkit("ha"));
        t.take("ha");
        cleaner.unload(t);
        assertEquals("B", sim.who("ha"));
    }

    // ---- finding 10: bootstrap plugins that came with the server start

    @Test
    void aBootstrapOnlyPluginRanksBelowABukkitTwinEvenWhenNobodyTaggedIt() {
        var p = sim.plugin("P");
        var q = sim.plugin("Q");
        var t = sim.plugin("T");
        p.api("L");
        sim.map.put("q:L", q.makeBukkit("L"));
        t.take("L");
        sim.bootstrapOnlyMetas.add(p.meta);
        cleaner.unload(t);
        assertEquals("Q", sim.who("L"));
    }

    // ---- finding 12: commands.yml aliases

    @Test
    void anAliasTakesItsLabelFromTheTargetItselfAndFromVanillaButNeverFromAnotherPlugin() {
        sim.aliases.put("gm", new String[]{"tgm $1"});
        sim.aliases.put("tp2", new String[]{"tgm"});
        sim.aliases.put("held", new String[]{"tgm"});
        var vanilla = sim.vanilla("tp2");
        var b = sim.plugin("B");
        b.bukkit("held");
        var held = sim.at("held");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("gm");
        t.api("tgm");
        var outcome = precedence.apply(marks, t);

        assertEquals("alias", sim.who("gm"));
        assertEquals("alias", sim.who("tp2"));
        assertSame(held, sim.at("held"));
        assertEquals(List.of("gm", "tp2"), outcome.aliases());
        assertEquals("T", sim.who("t:gm"));
        assertNotSame(vanilla, sim.at("tp2"));
        cleaner.unload(t);
        assertSame(vanilla, sim.at("tp2"));
        assertNull(sim.at("gm"));
    }

    @Test
    void aFailedLoadRemovesTheAliasesItRegistered() {
        sim.aliases.put("hi", new String[]{"greet"});
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.bukkit("greet");
        assertEquals(List.of("hi"), precedence.apply(marks, t).aliases());
        assertEquals("alias", sim.who("hi"));
        cleaner.abandonLoad(t, marks);
        assertNull(sim.at("hi"));
        assertNull(sim.at("greet"));
    }

    @Test
    void anAliasWithSpacesInItsLabelIsSkipped() {
        sim.aliases.put("hi there", new String[]{"greet"});
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.bukkit("greet");
        assertEquals(List.of(), precedence.apply(marks, t).aliases());
        assertNull(sim.at("hi there"));
    }

    // ---- finding 18: the server already delivered COMMANDS

    @Test
    void aPluginThatReloadedDataWhileEnablingIsNotFiredAtAndStillLeavesTheLabelsOfLivePlugins() {
        var b = sim.plugin("B");
        b.api("heal");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        sim.replaceDispatcher();
        b.api("heal");
        t.api("heal");
        var registrar = new FakeRegistrar();
        var events = new CommandEvents(sim, sim.ledger, registrar);

        var fired = assertDoesNotThrow(() -> events.fire((LifecycleEventOwner) t.plugin, Plugin.class,
            CommandEvents.OwnerKind.PLUGIN, marks, t));

        assertTrue(fired.skipped());
        assertEquals(List.of(), fired.labels());
        assertEquals(List.of(), registrar.calls);
        var outcome = precedence.apply(marks, t);
        // N5 (d) of the re-check: rule 11 holds for the plugin that is being loaded as well
        assertEquals(List.of("heal"), outcome.yielded());
        assertEquals("B", sim.who("heal"));
        assertEquals("T", sim.who("t:heal"));
    }
}
