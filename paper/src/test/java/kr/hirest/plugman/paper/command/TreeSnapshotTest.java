package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The snapshot answers as a table of every node would, whatever a plugin does to the tree after it was taken. */
class TreeSnapshotTest {
    private static final List<String> LABELS = List.of("x", "y", "tp", "give");

    private static void change(Sim sim, Sim.Sp p, Random random) {
        var label = LABELS.get(random.nextInt(LABELS.size()));
        switch (random.nextInt(10)) {
            case 0 -> p.api(label, label + "a");
            case 1 -> p.bukkit(label);
            case 2 -> p.raw(label);
            case 3 -> p.mergeChild(label, "child" + random.nextInt(3));
            case 4 -> p.mergeCommand(label);
            case 5 -> p.mergeGrandchild(label, "sub", "below" + random.nextInt(3));
            case 6 -> p.mergeGuardedChild("minecraft:" + label, "guarded");
            case 7 -> sim.root().removeCommand(label);
            case 8 -> {
                var node = sim.root().getChild(label);
                sim.root().removeCommand(label);
                if (node != null) sim.root().addChild(node);
            }
            default -> {
                var from = sim.root().getChild("minecraft:give");
                var to = sim.root().getChild(label);
                if (from != null && to != null) for (var child : List.copyOf(from.getChildren())) if (to.getChild(child.getName()) == null) to.addChild(child);
            }
        }
    }

    private static Map<CommandNode<?>, Object> table(Sim sim) {
        var table = new IdentityHashMap<CommandNode<?>, Object>();
        for (var child : sim.root().getChildren()) collect(child, table);
        return table;
    }

    private static void collect(CommandNode<CommandSourceStack> node, Map<CommandNode<?>, Object> into) {
        if (into.containsKey(node)) return;
        into.put(node, node.getCommand());
        for (var child : node.getChildren()) collect(child, into);
    }

    @Test
    void itKnowsWhatTheTreeHadAndFindsWhatCameAndWhatChanged() {
        for (var seed = 0; seed < 1000; seed++) {
            var random = new Random(seed);
            var sim = new Sim();
            sim.vanilla("tp");
            sim.vanillaWithChild("give", "child");
            var plugin = sim.plugin("A");
            for (var i = random.nextInt(6); i > 0; i--) change(sim, plugin, random);
            var before = table(sim);
            var snapshot = TreeSnapshot.take(sim.root());
            var marks = CommandMarks.take(sim);
            for (var i = random.nextInt(6); i > 0; i--) change(sim, plugin, random);

            var added = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
            added.addAll(table(sim).keySet());
            added.removeIf(before::containsKey);
            assertEquals(added, snapshot.added(sim.root()), "seed " + seed);
            for (var node : before.keySet()) assertTrue(snapshot.contains(node));
            for (var node : added) assertFalse(snapshot.contains(node));
            var changed = new IdentityHashMap<CommandNode<?>, Boolean>();
            snapshot.changed((node, command) -> {
                assertEquals(before.get(node), command);
                changed.put(node, true);
            });
            before.forEach((node, command) -> assertEquals(command != node.getCommand(), changed.containsKey(node)));
            var roots = sim.root().getChildren().stream().filter(node -> marks.node(node.getName()) != node).toList();
            assertEquals(roots, marks.changed(sim), "seed " + seed);
        }
    }

    @Test
    void aLookAsksAndChangesNothing() {
        var sim = new Sim();
        sim.vanillaWithChild("give", "child");
        for (var name : List.of("A", "B")) {
            var plugin = sim.plugin(name);
            for (var i = 0; i < 40; i++) plugin.api("x" + i);
            plugin.bukkit("own");
            plugin.mergeChild("give", "of" + name);
            plugin.mergeCommand("minecraft:give");
        }
        var before = table(sim);
        var order = List.copyOf(sim.root().getChildren());
        var look = new CommandLook(sim);
        for (var i = 0; i < 20; i++) {
            look.owners();
            look.copyRoot();
        }
        var now = table(sim);
        assertEquals(before.keySet(), now.keySet());
        before.forEach((node, command) -> assertTrue(now.get(node) == command));
        var after = List.copyOf(sim.root().getChildren());
        assertEquals(order.size(), after.size());
        for (var i = 0; i < order.size(); i++) assertTrue(order.get(i) == after.get(i));
        assertFalse(look.setCommand(order.getFirst(), null));
    }

    @Test
    void aRootThatThrowsIsInTheSnapshotWithoutItsChildrenAndTheOthersAreWhole() {
        var sim = new Sim();
        var give = sim.vanillaWithChild("give", "child");
        sim.root().addChild(new com.mojang.brigadier.tree.LiteralCommandNode<CommandSourceStack>("bomb", null, source -> true, null, null, false) {
            @Override
            public java.util.Collection<CommandNode<CommandSourceStack>> getChildren() {
                throw new IllegalStateException("bomb");
            }
        });
        var plugin = sim.plugin("A");
        plugin.raw("after");
        var snapshot = TreeSnapshot.take(sim.root());
        for (var node : List.of(give, give.getChild("child"), sim.at("bomb"), sim.at("after"), sim.at("after").getChild("sub"))) assertTrue(snapshot.contains(node));
        plugin.mergeChild("give", "more");
        assertTrue(snapshot.added(sim.root()).contains(give.getChild("more")));
        snapshot.changed((node, command) -> {
            throw new AssertionError(node);
        });
    }

    @Test
    void aSmallTreeDoesNotMakeTheNextSnapshotOfABigOneGrow() {
        var big = new Sim();
        for (var i = 0; i < 3000; i++) big.vanilla("v" + i);
        TreeSnapshot.take(big.root());
        TreeSnapshot.take(new Sim().root());
        assertTrue(TreeSnapshot.take(new Sim().root()).capacity() >= 6000, "as large as the largest tree so far");
    }
}
