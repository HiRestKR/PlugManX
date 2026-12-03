package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import kr.hirest.plugman.core.model.MessageKey;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Findings N5, N7 and N9 of the re-check: yields as a state, runtime aliases in a reload, what a load may put back. */
class RecheckPrecedenceTest {
    private final Sim sim = new Sim();
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
    private final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);

    /** Plays the handlers of the fired owner. */
    private static final class FakeRegistrar implements CommandEvents.Registrar {
        Runnable handlers = () -> {
        };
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
            handlers.run();
        }
    }

    /** What the engine does at the end of every operation, and the start of the next one. */
    private void nextOperation() {
        precedence.settle();
        sim.ledger.endOperation();
        sim.ledger.beginOperation();
    }

    private Sim.Sp load(String name, java.util.function.Consumer<Sim.Sp> registrations) {
        var marks = precedence.begin(name);
        var plugin = sim.plugin(name);
        registrations.accept(plugin);
        precedence.apply(marks, plugin);
        return plugin;
    }

    private void unload(Sim.Sp plugin) {
        cleaner.unload(plugin).close();
        sim.unlist(plugin);
    }

    // ---- N5: yields describe the state at the end of an operation

    @Test
    void aYieldSurvivesTheReloadOfThePluginThatHoldsTheLabel() {
        var b = sim.plugin("B");
        b.bukkit("heal");
        var a = load("A", p -> p.api("heal"));
        assertEquals("B", sim.who("heal"));
        nextOperation();

        unload(b);
        var again = load("B", p -> p.bukkit("heal"));
        assertEquals("B", sim.who("heal"));
        nextOperation();

        sim.replaceDispatcher();
        a.api("heal");
        assertEquals("A", sim.who("heal"), "the server lets the Brigadier command override the moved Bukkit node");
        precedence.afterDataReload();

        assertEquals("B", sim.who("heal"));
        assertSame(again.plugin, sim.plugins.getLast());
    }

    @Test
    void anAliasThatWasDeniedIsStillDeniedAfterTheHolderWasReloadedAndDataWasReloaded() {
        var b = sim.plugin("B");
        b.api("bcmd", "ha");
        var t = load("T", p -> p.api("tcmd", "ha"));
        assertEquals("B", sim.who("ha"));
        assertEquals("T", sim.who("t:ha"));
        nextOperation();

        unload(b);
        var again = load("B", p -> p.api("bcmd", "ha"));
        assertEquals("B", sim.who("ha"));
        nextOperation();

        // B's handler is behind T's now
        sim.replaceDispatcher();
        t.api("tcmd", "ha");
        again.api("bcmd", "ha");
        assertEquals("T", sim.who("ha"));
        precedence.afterDataReload();

        assertEquals("B", sim.who("ha"));
        assertEquals("T", sim.who("t:ha"));
    }

    @Test
    void aYieldToATemporaryCopyInABundleIsNotKept() {
        var a = sim.plugin("A");
        a.bukkit("heal");
        var c = sim.plugin("C");
        c.bukkit("heal");
        load("B", p -> p.api("heal"));
        assertEquals("A", sim.who("heal"));
        nextOperation();

        // the bundle A + B is reloaded, B comes up first and meets the copy of C's twin
        var oldB = sim.sims.stream().filter(s -> s.name.equals("B")).findFirst().orElseThrow();
        unload(oldB);
        unload(a);
        assertEquals("C", sim.who("heal"));
        var b = load("B", p -> p.api("heal"));
        assertEquals("C", sim.who("heal"));
        load("A", p -> p.bukkit("heal"));
        assertEquals("A", sim.who("heal"));
        nextOperation();
        assertFalse(sim.ledger.yields().contains(new CommandLedger.Yield("B", "heal", "C")), sim.ledger.yields().toString());
        assertTrue(sim.ledger.yields().contains(new CommandLedger.Yield("B", "heal", "A")), sim.ledger.yields().toString());

        sim.replaceDispatcher();
        b.api("heal");
        assertEquals("B", sim.who("heal"));
        precedence.afterDataReload();

        assertEquals("A", sim.who("heal"));
    }

    @Test
    void aFreshPluginThatReloadsDataWhileEnablingDoesNotKeepALabelOfALivePlugin() {
        var b = sim.plugin("B");
        b.api("heal");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        // the server delivers COMMANDS itself, in handler order
        sim.replaceDispatcher();
        b.api("heal");
        t.api("heal");
        t.api("own");
        precedence.afterDataReload();
        assertEquals("T", sim.who("heal"));

        var outcome = precedence.apply(marks, t);

        assertEquals("B", sim.who("heal"));
        assertEquals("T", sim.who("t:heal"));
        assertEquals("T", sim.who("own"));
        assertEquals(List.of("heal"), outcome.yielded());
    }

    @Test
    void aReloadedPluginThatReloadsDataWhileEnablingStaysShadowedWhereItWasAndKeepsWhatItHeld() {
        var b = sim.plugin("B");
        b.api("heal");
        b.api("both");
        var t = load("T", p -> p.api("heal"));
        t.take("mine");
        nextOperation();
        // T registered "both" at the start and held it
        t.api("both");
        assertEquals("T", sim.who("both"));

        unload(t);
        var marks = precedence.begin("T");
        var again = sim.plugin("T");
        sim.replaceDispatcher();
        b.api("heal");
        b.api("both");
        again.api("heal");
        again.api("both");
        precedence.afterDataReload();
        precedence.apply(marks, again);

        assertEquals("B", sim.who("heal"));
        assertEquals("T", sim.who("both"));
    }

    @Test
    void aYieldIsDroppedWhenTheOperationEndsWithoutThePlugin() {
        var b = sim.plugin("B");
        b.api("heal");
        var a = load("A", p -> p.api("heal"));
        assertEquals(List.of(new CommandLedger.Yield("A", "heal", "B")), sim.ledger.yields());
        nextOperation();
        assertEquals(List.of(new CommandLedger.Yield("A", "heal", "B")), sim.ledger.yields());

        unload(a);
        nextOperation();

        assertEquals(List.of(), sim.ledger.yields());
    }

    // ---- N7: a commands.yml alias that a load registered

    @Test
    void aReloadKeepsTheAliasThatWasRegisteredForThePlugin() {
        sim.aliases.put("gm", new String[]{"t:gm"});
        var t = load("T", p -> p.api("gm"));
        assertEquals("alias", sim.who("gm"));
        nextOperation();
        load("B", p -> p.api("gm"));
        assertEquals("alias", sim.who("gm"));
        assertEquals("B", sim.who("b:gm"));
        nextOperation();

        unload(t);
        load("T", p -> p.api("gm"));

        assertEquals("alias", sim.who("gm"));
        assertEquals("B", sim.who("b:gm"));
        assertEquals("T", sim.who("t:gm"));
    }

    @Test
    void aReloadThatNoLongerHasTheTargetOfTheAliasLeavesTheLabelToTheOtherPlugin() {
        sim.aliases.put("gm", new String[]{"t:gm"});
        var t = load("T", p -> p.api("gm"));
        nextOperation();
        load("B", p -> p.api("gm"));
        nextOperation();

        unload(t);
        assertEquals("B", sim.who("gm"));
        load("T", p -> p.api("other"));

        assertEquals("B", sim.who("gm"));
    }

    @Test
    void anAliasWhoseTargetIsStillThereAfterTheUnloadStays() {
        var vanilla = sim.vanilla("heal");
        sim.aliases.put("h", new String[]{"heal"});
        var t = load("T", p -> p.api("heal"));
        assertEquals("alias", sim.who("h"));
        var alias = sim.at("h");
        nextOperation();

        unload(t);

        assertSame(vanilla, sim.at("heal"));
        assertSame(alias, sim.at("h"), "the server would have registered it without the plugin as well");
    }

    @Test
    void anAliasIsStillRemovedWithItsTargetAfterADataReload() {
        sim.aliases.put("g2", new String[]{"t:gm"});
        var t = load("T", p -> p.api("gm"));
        assertEquals("alias", sim.who("g2"));
        nextOperation();
        sim.replaceDispatcher();
        t.api("gm");
        precedence.afterDataReload();
        assertEquals("alias", sim.who("g2"), "the server moved the alias node to the new tree");

        unload(t);

        assertNull(sim.at("g2"));
    }

    @Test
    void anAliasWhoseTargetADataReloadDroppedGoesAndComesBackWithTheTarget() {
        sim.aliases.put("g3", new String[]{"rawcmd"});
        var t = load("T", p -> p.rawGuarded("rawcmd"));
        assertEquals("alias", sim.who("g3"));
        nextOperation();

        // a command that was put into the dispatcher directly is not registered again by the server
        sim.replaceDispatcher();
        var reapplied = precedence.afterDataReload();

        assertNull(sim.at("g3"));
        assertEquals(List.of("g3"), reapplied.labels());
        unload(t);
        load("T", p -> p.rawGuarded("rawcmd"));
        assertEquals("alias", sim.who("g3"));
    }

    // ---- N9: only what the load itself took is put back

    @Test
    void aFailedLoadDoesNotUndoWhatAnotherPluginDidToItsOwnLabelsMeanwhile() {
        var x = sim.plugin("X");
        x.bukkit("xcmd");
        x.api("xgone");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("tcmd");
        // a listener of X for the enable event of T registers one of its commands again and takes another one out
        sim.map.remove("xcmd");
        x.bukkit("xcmd");
        var fresh = sim.at("xcmd");
        sim.nms.getRoot().removeCommand("xgone");

        var result = cleaner.abandonLoad(t, marks);

        assertSame(fresh, sim.at("xcmd"));
        assertNull(sim.at("xgone"));
        assertNull(sim.at("tcmd"));
        assertTrue(result.residues().stream().anyMatch(r -> r.key() == MessageKey.RESIDUE_COMMAND && r.args().equals(List.of("xgone"))),
            result.residues().toString());
    }

    @Test
    void aLoadDoesNotPutBackACommandThatItsOwnerTookOutMeanwhile() {
        var x = sim.plugin("X");
        x.api("xgone");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        t.api("tcmd");
        sim.nms.getRoot().removeCommand("xgone");

        var outcome = precedence.apply(marks, t);

        assertNull(sim.at("xgone"));
        assertEquals(List.of(), outcome.yielded());
        assertTrue(outcome.residues().stream().anyMatch(r -> r.key() == MessageKey.RESIDUE_COMMAND && r.args().equals(List.of("xgone"))),
            outcome.residues().toString());
    }

    @Test
    void aCommandOfAnotherPluginThatTheTargetsOwnHandlerRemovedIsPutBack() {
        var b = sim.plugin("B");
        b.api("heal");
        var heal = sim.at("heal");
        var marks = precedence.begin("T");
        var t = sim.plugin("T");
        var registrar = new FakeRegistrar();
        registrar.handlers = () -> sim.nms.getRoot().removeCommand("heal");
        new CommandEvents(sim, sim.ledger, registrar).fire(t.plugin, Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, t);
        assertNull(sim.at("heal"));

        var outcome = precedence.apply(marks, t);

        assertSame(heal, sim.at("heal"));
        assertEquals(List.of("heal"), outcome.yielded());
    }

    @Test
    void aNodeWithoutCodeOfTheTargetThatItsOwnHandlerPutOnALabelOfAnotherPluginGivesWay() {
        var b = sim.plugin("B");
        b.api("heal");
        var heal = sim.at("heal");
        var library = sim.plugin("Library");
        for (boolean failing : new boolean[]{false, true}) {
            var marks = precedence.begin("T");
            var t = sim.plugin("T");
            var registrar = new FakeRegistrar();
            // the command is made of code that another plugin defines, as with a command library
            registrar.handlers = () -> library.take("heal");
            new CommandEvents(sim, sim.ledger, registrar).fire(t.plugin, Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, t);
            assertEquals("Library", sim.who("heal"));

            if (failing) cleaner.abandonLoad(t, marks);
            else assertEquals(List.of("heal"), precedence.apply(marks, t).yielded());

            assertSame(heal, sim.at("heal"));
            sim.unlist(t);
        }
    }

    @Test
    void aFailedLoadPutsBackWhatTheTargetsOwnHandlerRemovedAndWhatTheLoadWithdrew() {
        var b = sim.plugin("B");
        b.api("heal");
        var t = sim.plugin("T");
        t.api("heal");
        b.api("gone");
        var gone = sim.at("gone");
        unload(t);
        var copy = sim.at("heal");
        assertEquals("B", sim.who("heal"));

        var marks = precedence.begin("T");
        assertNull(sim.at("heal"), "the copy was withdrawn for the new instance");
        var again = sim.plugin("T");
        var registrar = new FakeRegistrar();
        registrar.handlers = () -> sim.nms.getRoot().removeCommand("gone");
        new CommandEvents(sim, sim.ledger, registrar).fire(again.plugin, Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, again);
        cleaner.abandonLoad(again, marks);

        assertSame(copy, sim.at("heal"));
        assertSame(gone, sim.at("gone"));
    }
}
