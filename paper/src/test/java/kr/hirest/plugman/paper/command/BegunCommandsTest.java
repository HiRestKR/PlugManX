package kr.hirest.plugman.paper.command;

import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Commands of plugins that are loaded in two phases (K30, D3), on the real tree. */
class BegunCommandsTest {
    /** A server with what is needed for loads. */
    private static final class World {
        final Sim sim = new Sim();
        final CommandCleaner cleaner = new CommandCleaner(sim, sim.ledger);
        final CommandPrecedence precedence = new CommandPrecedence(sim, sim.ledger);
        final BegunCommands phases = new BegunCommands(sim, sim.ledger, precedence);

        void unload(Sim.Sp plugin) {
            cleaner.unload(plugin);
            sim.unlist(plugin);
        }

        Load begin(String name, Consumer<Sim.Sp> code) {
            var marks = precedence.begin(name);
            var plugin = sim.plugin(name);
            code.accept(plugin);
            return new Load(this, plugin, phases.pause(marks, plugin));
        }

        Sim.Sp whole(String name, Consumer<Sim.Sp> first, Consumer<Sim.Sp> second) {
            var marks = precedence.begin(name);
            var plugin = sim.plugin(name);
            first.accept(plugin);
            second.accept(plugin);
            precedence.apply(marks, plugin);
            return plugin;
        }

        Map<String, String> owners() {
            var out = new TreeMap<String, String>();
            sim.ids().keySet().forEach(label -> out.put(label, sim.who(label)));
            return out;
        }
    }

    private record Load(World world, Sim.Sp plugin, BegunCommands.Begun begun) {
        CommandPrecedence.Outcome complete(Consumer<Sim.Sp> code) {
            var resumed = world.phases.resume(begun, plugin);
            code.accept(plugin);
            return world.precedence.apply(resumed.marks(), plugin);
        }

        void withdraw() {
            world.cleaner.abandonLoad(plugin, world.phases.resume(begun, plugin).marks());
            world.sim.unlist(plugin);
        }

        void fail(Consumer<Sim.Sp> code) {
            var resumed = world.phases.resume(begun, plugin);
            code.accept(plugin);
            world.cleaner.abandonLoad(plugin, resumed.marks());
            world.sim.unlist(plugin);
        }
    }

    private static final Consumer<Sim.Sp> NOTHING = plugin -> {
    };

    private final World w = new World();

    // ---- shadowing

    @Test
    void bothRegisteredFirstAndTheEarlierOneKeepsTheLabelOnAFreshLoad() {
        var a = w.begin("A", p -> p.bootstrapApi("x"));
        var b = w.begin("B", p -> p.bootstrapApi("x"));
        assertEquals("A", w.sim.who("x"));
        a.complete(NOTHING);
        b.complete(NOTHING);
        assertEquals("A", w.sim.who("x"));
        assertEquals("B", w.sim.who("b:x"));
    }

    @Test
    void theOneThatHeldTheLabelBeforeKeepsItWhicheverPhaseItRegistersIn() {
        for (var holder : List.of("A", "B")) {
            for (var phase : List.of("first", "second")) {
                var world = new World();
                var a = world.sim.plugin("A");
                var b = world.sim.plugin("B");
                (holder.equals("A") ? b : a).api("x");
                (holder.equals("A") ? a : b).api("x");
                assertEquals(holder, world.sim.who("x"));
                world.unload(b);
                world.unload(a);
                Consumer<Sim.Sp> code = p -> p.api("x");
                var first = phase.equals("first");
                var begunA = world.begin("A", first ? code : NOTHING);
                var begunB = world.begin("B", first ? code : NOTHING);
                begunA.complete(first ? NOTHING : code);
                begunB.complete(first ? NOTHING : code);
                assertEquals(holder, world.sim.who("x"), holder + " " + phase);
                assertEquals("A", world.sim.who("a:x"));
                assertEquals("B", world.sim.who("b:x"));
            }
        }
    }

    @Test
    void theSecondPhaseOfTheHolderTakesBackWhatTheFirstPhaseOfAnotherHasTaken() {
        var a = w.sim.plugin("A");
        var b = w.sim.plugin("B");
        b.api("x");
        a.api("x");
        w.unload(b);
        w.unload(a);
        var begunA = w.begin("A", NOTHING);
        var begunB = w.begin("B", p -> p.api("x"));
        assertEquals("B", w.sim.who("x"));
        begunA.complete(p -> p.api("x"));
        begunB.complete(NOTHING);
        assertEquals("A", w.sim.who("x"));
    }

    @Test
    void aBegunPluginNeverTakesTheLabelOfALivePluginNeitherFirstNorLater() {
        var other = w.sim.plugin("Other");
        other.api("x");
        other.api("y");
        var before = w.sim.ids();
        var a = w.begin("A", p -> p.api("x"));
        assertSame(before.get("x"), w.sim.at("x"));
        a.complete(p -> p.api("y"));
        assertSame(before.get("x"), w.sim.at("x"));
        assertSame(before.get("y"), w.sim.at("y"));
    }

    @Test
    void registeringAgainInTheSecondPhaseIsNoGivingWay() {
        var vanilla = w.sim.vanilla("tp");
        var a = w.begin("A", p -> {
            p.api("x");
            p.api("tp");
        });
        var outcome = a.complete(p -> {
            p.api("x");
            p.api("tp");
        });
        assertEquals(List.of(), outcome.yielded());
        assertEquals("A", w.sim.who("x"));
        assertEquals("A", w.sim.who("tp"));
        w.unload(a.plugin());
        assertSame(vanilla, w.sim.at("tp"), "the server's own node is what was displaced");
        assertNull(w.sim.at("x"));
    }

    /** Whatever registers when, a reload in two phases gives the labels to whom a reload one after the other gives them. */
    @Test
    void aReloadInTwoPhasesEndsAsOneAfterTheOther() {
        for (var seed = 0; seed < 400; seed++) {
            var owners = new ArrayList<Map<String, String>>();
            for (var staged : List.of(false, true)) owners.add(reload(new Random(seed), staged));
            assertEquals(owners.get(0), owners.get(1), "seed " + seed);
        }
    }

    private static Map<String, String> reload(Random random, boolean staged) {
        var world = new World();
        world.sim.vanilla("tp");
        var other = world.sim.plugin("Other");
        if (random.nextBoolean()) other.api("y");
        var names = List.of("A", "B", "C");
        var labels = List.of("x", "y", "tp");
        var bukkit = new HashSet<String>();
        BiConsumer<Sim.Sp, String> register = (plugin, label) -> {
            if (bukkit.contains(plugin.name + label)) plugin.bukkit(label);
            else plugin.api(label);
        };
        var first = new LinkedHashMap<String, List<String>>();
        var second = new LinkedHashMap<String, List<String>>();
        var running = new ArrayList<Sim.Sp>();
        for (var name : names) {
            first.put(name, new ArrayList<>());
            second.put(name, new ArrayList<>());
            for (var label : labels) if (random.nextInt(4) == 0) bukkit.add(name + label);
            for (var label : labels) if (random.nextBoolean()) (random.nextBoolean() ? first : second).get(name).add(label);
            running.add(world.sim.plugin(name));
        }
        // who registered last holds a label before the operation, unless the other plugin has it
        for (var name : shuffled(names, random)) {
            var plugin = running.get(names.indexOf(name));
            for (var label : labels) {
                if (!first.get(name).contains(label) && !second.get(name).contains(label)) continue;
                var held = world.sim.at(label);
                register.accept(plugin, label);
                if (held != null && world.sim.at("other:" + label) != null) {
                    world.sim.root().removeCommand(label);
                    world.sim.root().addChild(held);
                }
            }
        }
        for (var plugin : running.reversed()) world.unload(plugin);
        if (staged) {
            var loads = new ArrayList<Load>();
            for (var name : names) loads.add(world.begin(name, p -> first.get(name).forEach(label -> register.accept(p, label))));
            for (var load : loads) load.complete(p -> second.get(p.name).forEach(label -> register.accept(p, label)));
        } else {
            for (var name : names) world.whole(name, p -> first.get(name).forEach(label -> register.accept(p, label)), p -> second.get(name).forEach(label -> register.accept(p, label)));
        }
        world.precedence.settle();
        return world.owners();
    }

    private static List<String> shuffled(List<String> names, Random random) {
        var copy = new ArrayList<>(names);
        java.util.Collections.shuffle(copy, random);
        return copy;
    }

    @Test
    void aCommandThatOnlyTakesAFreeLabelGetsItsOwnBackInTheSecondPhase() {
        var b = w.sim.plugin("B");
        var t = w.sim.plugin("T");
        t.bukkit("heal", "ha");
        b.bukkit("heal");
        w.unload(t);
        assertEquals("B", w.sim.who("heal"));
        w.begin("T", NOTHING).complete(p -> p.bukkit("heal", "ha"));
        assertEquals("T", w.sim.who("heal"));
        assertEquals("T", w.sim.who("ha"));
        assertEquals("B", w.sim.who("b:heal"));
    }

    // ---- taking back

    @Test
    void withdrawingInReverseLeavesTheTreeAsItWas() {
        w.sim.vanilla("tp");
        var other = w.sim.plugin("Other");
        other.api("x");
        other.bukkit("z");
        var before = w.sim.ids();
        var a = w.begin("A", p -> {
            p.api("x");
            p.api("tp");
            p.mergeChild("z", "child");
            p.bukkit("own");
        });
        var b = w.begin("B", p -> {
            p.api("own");
            p.api("tp");
            p.mergeCommand("minecraft:tp");
        });
        b.withdraw();
        a.withdraw();
        assertEquals(before.keySet(), w.sim.ids().keySet());
        w.sim.assertOthersSame(before);
        assertNull(w.sim.at("z").getChild("child"), "a child merged into another plugin's node goes too");
        assertEquals(before.get("minecraft:tp").getCommand(), w.sim.at("minecraft:tp").getCommand());
    }

    @Test
    void aFailureOfOneMemberTakesNothingThatAnotherAddedInItsFirstPhase() {
        var a = w.begin("A", p -> p.api("a1"));
        var b = w.begin("B", p -> p.api("b1", "b2"));
        var own = w.sim.at("b1");
        a.fail(p -> p.api("a2"));
        assertNull(w.sim.at("a1"));
        assertNull(w.sim.at("a2"));
        assertSame(own, w.sim.at("b1"));
        assertNotNull(w.sim.at("b2"));
        b.complete(NOTHING);
        assertSame(own, w.sim.at("b1"));
    }

    @Test
    void aNodeOfAMemberThatWasUndoneBeforeNeverComesBack() {
        var before = w.sim.plugin("B");
        before.api("x");
        w.unload(before);
        var c = w.begin("C", p -> p.api("x"));
        var b = w.begin("B", p -> p.api("x"));
        assertEquals("B", w.sim.who("x"));
        c.fail(NOTHING);
        b.withdraw();
        assertNull(w.sim.at("x"), "C is gone, so its node must not be there");
        for (var label : List.of("b:x", "c:x")) assertNull(w.sim.at(label));
    }

    @Test
    void whatTheUndoneMemberHadCoveredComesBackInstead() {
        var vanilla = w.sim.vanilla("tp");
        var before = w.sim.plugin("B");
        before.api("tp");
        w.unload(before);
        w.sim.root().removeCommand("tp");
        w.sim.root().addChild(vanilla);
        var c = w.begin("C", p -> p.api("tp"));
        var b = w.begin("B", p -> p.api("tp"));
        assertEquals("B", w.sim.who("tp"));
        c.fail(NOTHING);
        b.withdraw();
        assertSame(vanilla, w.sim.at("tp"));
    }

    /** In whatever order members are undone and completed, nothing of one that is down is left, and everybody else has what they had. */
    @Test
    void noOrderOfUndoingLeavesAnythingBehind() {
        for (var seed = 0; seed < 600; seed++) {
            var random = new Random(seed);
            var world = new World();
            world.sim.vanilla("tp");
            var other = world.sim.plugin("Other");
            if (random.nextBoolean()) other.api("y");
            var names = List.of("A", "B", "C");
            var labels = List.of("x", "y", "tp");
            var running = new ArrayList<Sim.Sp>();
            for (var name : shuffled(names, random)) {
                var plugin = world.sim.plugin(name);
                running.add(plugin);
                for (var label : labels) if (random.nextBoolean()) plugin.api(label);
            }
            for (var plugin : running.reversed()) world.unload(plugin);
            var down = world.owners();
            Consumer<Sim.Sp> code = p -> {
                for (var label : labels) {
                    if (!random.nextBoolean()) continue;
                    switch (random.nextInt(3)) {
                        case 0 -> p.api(label);
                        case 1 -> p.bukkit(label);
                        default -> p.bootstrapApi(label);
                    }
                }
            };
            var loads = new ArrayList<Load>();
            for (var name : names) loads.add(world.begin(name, code));
            java.util.Collections.shuffle(loads, random);
            var completed = new ArrayList<Load>();
            for (var load : loads) {
                switch (random.nextInt(3)) {
                    case 0 -> load.withdraw();
                    case 1 -> load.fail(code);
                    default -> {
                        load.complete(code);
                        completed.add(load);
                    }
                }
                for (var one : loads) {
                    if (world.sim.plugins.contains(one.plugin().plugin)) continue;
                    for (var node : world.sim.ids().values()) assertFalse(world.cleaner.snapshot(one.plugin()).owned().contains(node.getName()), "seed " + seed);
                }
            }
            for (var load : completed) world.unload(load.plugin());
            world.precedence.settle();
            assertEquals(down, world.owners(), "seed " + seed);
        }
    }

    @Test
    void rawNodesThatADataReloadBroughtBackAreTheMembersOwn() {
        var a = w.begin("A", p -> p.raw("r"));
        w.sim.replaceDispatcher();
        a.plugin().raw("r");
        w.precedence.afterDataReload();
        var outcome = a.complete(p -> p.api("r"));
        assertEquals(List.of(), outcome.yielded());
        assertEquals("A", w.sim.who("r"));
        assertNotNull(w.sim.at("r").wrappedCached, "the newer registration stands");
    }

    @Test
    void aRedirectIntoTheOwnTreeIsTheMembersOwn() {
        var a = w.begin("A", p -> {
            p.raw("r");
            p.rawRedirect("short", w.sim.at("r").getChild("sub"));
        });
        assertTrue(a.begun().own().containsKey("short"));
        assertEquals(List.of(), a.complete(p -> p.api("short")).yielded());
        assertEquals("A", w.sim.who("short"));
    }

    @Test
    void aLabelThatAnotherPluginTookOutInBetweenIsNoResidue() {
        var other = w.sim.plugin("Other");
        other.api("x");
        var a = w.begin("A", p -> p.api("a1"));
        w.sim.root().removeCommand("x");
        var result = w.cleaner.abandonLoad(a.plugin(), w.phases.resume(a.begun(), a.plugin()).marks());
        assertEquals(List.of(), result.residues());
        assertNull(w.sim.at("x"));
    }

    @Test
    void whatWasWithdrawnForAPluginIsBackWhileItIsBegun() {
        var b = w.sim.plugin("B");
        var a = w.sim.plugin("A");
        b.api("x");
        a.api("x");
        w.unload(a);
        var copy = w.sim.at("x");
        assertEquals("B", w.sim.who("x"));
        var begun = w.begin("A", NOTHING);
        assertSame(copy, w.sim.at("x"));
        begun.complete(p -> p.api("x"));
        assertEquals("A", w.sim.who("x"));
    }

    // ---- the event

    @Test
    void theEventOfThePluginIsDeliveredAlthoughNodesOfItsFirstPhaseAreInTheTree() {
        var a = w.begin("A", p -> p.bootstrapApi("boot"));
        var marks = w.phases.resume(a.begun(), a.plugin()).marks();
        var fired = fire(a.plugin(), marks, () -> a.plugin().api("more"));
        assertFalse(fired.skipped());
        assertTrue(fired.labels().contains("more"));
        w.precedence.apply(marks, a.plugin());
        assertEquals("A", w.sim.who("boot"));
        assertEquals("A", w.sim.who("more"));
    }

    @Test
    void aDataReloadInTheSecondPhaseOfOneMemberDoesNotHarmTheNext() {
        var other = w.sim.plugin("Other");
        other.api("x");
        var a = w.begin("A", NOTHING);
        var b = w.begin("B", p -> p.bootstrapApi("boot"));
        a.complete(p -> {
            w.sim.replaceDispatcher();
            other.api("x");
            p.api("a1");
            // the server delivers the event to everybody, so B wins the label on the new tree
            b.plugin().api("boot");
            b.plugin().api("x");
            w.precedence.afterDataReload();
        });
        assertEquals("B", w.sim.who("x"));
        var resumed = w.phases.resume(b.begun(), b.plugin());
        assertTrue(resumed.yielded().contains("x"));
        var fired = fire(b.plugin(), resumed.marks(), () -> {
            b.plugin().api("boot");
            b.plugin().api("b1");
        });
        assertFalse(fired.skipped(), "the new marks are of the new tree");
        w.precedence.apply(resumed.marks(), b.plugin());
        assertEquals("Other", w.sim.who("x"));
        assertEquals("B", w.sim.who("boot"));
        assertEquals("B", w.sim.who("b1"));
        assertEquals("A", w.sim.who("a1"));
        w.unload(b.plugin());
        for (var label : List.of("boot", "b:boot", "b1", "b:b1", "b:x")) assertNull(w.sim.at(label), label);
    }

    @Test
    void aBegunMemberCanBeWithdrawnAfterADataReload() {
        var b = w.begin("B", p -> p.api("b1"));
        w.sim.replaceDispatcher();
        b.plugin().api("b1");
        w.precedence.afterDataReload();
        b.withdraw();
        assertNull(w.sim.at("b1"));
        assertNull(w.sim.at("b:b1"));
    }

    private CommandEvents.Fired fire(Sim.Sp plugin, CommandMarks marks, Runnable handlers) {
        return new CommandEvents(w.sim, w.sim.ledger, new CommandEvents.Registrar() {
            @Override
            public boolean invalid() {
                return true;
            }

            @Override
            public void setValid() {
            }

            @Override
            public void invalidate() {
            }

            @Override
            public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> type) {
                handlers.run();
            }
        }).fire(plugin.plugin, Plugin.class, CommandEvents.OwnerKind.PLUGIN, marks, plugin);
    }
}
