package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommandEventsTest {
    /** Records what the events code does to the registrar; the body plays the handlers of the fired owner. */
    private static final class FakeRegistrar implements CommandEvents.Registrar {
        boolean invalid;
        final List<String> calls = new ArrayList<>();
        Runnable handlers = () -> {
        };
        RuntimeException failure;
        LifecycleEventOwner firedFor;
        Class<?> firedClass;

        @Override
        public boolean invalid() {
            return invalid;
        }

        @Override
        public void setValid() {
            invalid = false;
            calls.add("valid");
        }

        @Override
        public void invalidate() {
            invalid = true;
            calls.add("invalid");
        }

        @Override
        public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass) {
            calls.add("fire");
            firedFor = owner;
            firedClass = ownerClass;
            handlers.run();
            if (failure != null) throw failure;
        }
    }

    private final Sim sim = new Sim();
    private final FakeRegistrar registrar = new FakeRegistrar();
    private final CommandEvents events = new CommandEvents(sim, sim.ledger, registrar);
    private final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);

    private CommandEvents.Fired fire(Sim.Sp target, CommandEvents.OwnerKind kind, CommandMarks marks) {
        return events.fire((LifecycleEventOwner) target.plugin, Plugin.class, kind, marks, target);
    }

    @Test
    void theValidityFlagComesBackWhateverItWasAndEvenWhenAHandlerThrows() {
        var t = sim.plugin("T");
        for (boolean was : new boolean[]{false, true}) {
            registrar.invalid = was;
            registrar.calls.clear();
            fire(t, CommandEvents.OwnerKind.PLUGIN, CommandMarks.take(sim));
            assertEquals(was, registrar.invalid);
            assertEquals(List.of("valid", "fire", was ? "invalid" : "valid"), registrar.calls);
        }
        registrar.failure = new IllegalStateException("handler");
        for (boolean was : new boolean[]{false, true}) {
            registrar.invalid = was;
            assertThrows(IllegalStateException.class, () -> fire(t, CommandEvents.OwnerKind.PLUGIN, CommandMarks.take(sim)));
            assertEquals(was, registrar.invalid);
        }
    }

    @Test
    void theEventGoesToTheNamedOwnerAndTheOtherPluginsKeepTheirNodes() {
        var x = sim.plugin("X");
        x.api("xcmd", "xa");
        x.bukkit("xbukkit");
        x.raw("xraw");
        sim.vanilla("tp");
        var before = sim.ids();
        var t = sim.plugin("T");
        var marks = CommandMarks.take(sim);
        registrar.handlers = () -> t.api("bar", "br");

        var fired = fire(t, CommandEvents.OwnerKind.PLUGIN, marks);

        assertSame(t.plugin, registrar.firedFor);
        assertSame(Plugin.class, registrar.firedClass);
        assertEquals(Set.of("bar", "br", "t:bar", "t:br"), Set.copyOf(fired.labels()));
        sim.assertOthersSame(before);
        assertEquals("T", sim.who("br"));
        assertEquals("T", sim.who("t:br"));
    }

    @Test
    void aBootstrapFireTagsTheNodesItAddsAndAPluginFireDoesNot() {
        var t = sim.plugin("T");
        var marks = CommandMarks.take(sim);
        registrar.handlers = () -> t.api("boot");
        fire(t, CommandEvents.OwnerKind.BOOTSTRAP, marks);
        assertTrue(sim.ledger.isBootstrap(sim.at("boot")));
        assertTrue(sim.ledger.isBootstrap(sim.at("t:boot")));

        registrar.handlers = () -> t.api("plain");
        fire(t, CommandEvents.OwnerKind.PLUGIN, marks);
        assertFalse(sim.ledger.isBootstrap(sim.at("plain")));
        assertTrue(sim.ledger.isBootstrap(sim.at("boot")));
    }

    @Test
    void firingAfterTheOldNodesWereRemovedGivesCompleteAliases() {
        var old = sim.plugin("T");
        old.api("bar", "br");
        cleaner.unload(old);
        sim.unlist(old);
        var t = sim.plugin("T");
        var marks = CommandMarks.take(sim);
        registrar.handlers = () -> t.api("bar", "br");
        fire(t, CommandEvents.OwnerKind.PLUGIN, marks);
        for (var label : List.of("bar", "br", "t:bar", "t:br")) assertEquals("T", sim.who(label), label);
        assertEquals(List.of("br", "t:br"), sim.at("bar").wrappedCached.apiCommandMeta.aliases().stream().sorted().toList());
    }

    @Test
    void itRefusesToFireOverTheOldNodesOfTheSamePlugin() {
        var old = sim.plugin("T");
        old.api("bar", "br");
        var t = sim.plugin("T");
        sim.unlist(old);
        var marks = CommandMarks.take(sim);
        var refused = assertThrows(CommandEvents.Refused.class, () -> fire(t, CommandEvents.OwnerKind.PLUGIN, marks));
        assertTrue(refused.getMessage().contains("old instance"), refused.getMessage());
        assertTrue(registrar.calls.isEmpty());
        assertNull(registrar.firedFor);
    }

    @Test
    void itRefusesWhenTheRegistrarWritesToAnotherDispatcher() {
        var t = sim.plugin("T");
        var marks = CommandMarks.take(sim);
        sim.mirrored = new Object();
        assertThrows(CommandEvents.Refused.class, () -> fire(t, CommandEvents.OwnerKind.PLUGIN, marks));
        assertTrue(registrar.calls.isEmpty());
    }

    @Test
    void itSkipsTheFireWhenADataReloadReplacedTheDispatcherSinceTheMarks() {
        var t = sim.plugin("T");
        var other = new Sim();
        var marks = CommandMarks.take(other);
        var fired = fire(t, CommandEvents.OwnerKind.PLUGIN, marks);
        assertTrue(fired.skipped());
        assertTrue(registrar.calls.isEmpty());
    }
}
