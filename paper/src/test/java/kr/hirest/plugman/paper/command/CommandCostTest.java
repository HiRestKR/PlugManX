package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Finding 16: what an unload and a load cost on a full tree, 60 plugins with 20 commands each and 4,000 vanilla nodes
 * shared with their twins. The budget is 2 ms for an unload and 1 ms for a load on the development PC; the assertions
 * leave a factor of five and use the lower quartile, because the machine is shared with other builds.
 */
class CommandCostTest {
    private static final int WARM_UP = 30;
    private static final int RUNS = 60;

    private static long median(long[] nanos) {
        var sorted = nanos.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    /** The lower quartile: what the code costs when the PC, which other builds share, leaves it alone. */
    private static long quiet(long[] nanos) {
        var sorted = nanos.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 4];
    }

    private void vanillaTree(Sim sim, int roots, int children) {
        for (int i = 0; i < roots; i++) {
            var builder = LiteralArgumentBuilder.<CommandSourceStack>literal("v" + i).executes(c -> 1);
            for (int k = 0; k < children; k++) {
                builder.then(LiteralArgumentBuilder.<CommandSourceStack>literal("c" + k).executes(c -> 1)
                    .then(LiteralArgumentBuilder.<CommandSourceStack>literal("d").executes(c -> 1)));
            }
            var node = builder.build();
            sim.nms.getRoot().addChild(node);
            sim.nms.getRoot().addChild(io.papermc.paper.command.brigadier.PaperBrigadier.copyLiteral("minecraft:v" + i, node));
        }
    }

    private void twentyCommands(Sim.Sp plugin, int number) {
        for (int k = 0; k < 7; k++) plugin.bukkit("b" + number + "x" + k);
        for (int k = 0; k < 7; k++) plugin.api("a" + number + "x" + k);
        for (int k = 0; k < 6; k++) plugin.raw("r" + number + "x" + k);
    }

    @Test
    void anUnloadAndALoadOnAFullTreeStayWithinTheBudgetWithAMarginOfFive() {
        var sim = new Sim();
        var cleaner = new CommandCleaner(sim, sim.ledger);
        var precedence = new CommandPrecedence(sim, sim.ledger);
        vanillaTree(sim, 100, 19);
        for (int p = 0; p < 60; p++) twentyCommands(sim.plugin("P" + p), p);
        int nodes = 0;
        for (var child : sim.nms.getRoot().getChildren()) nodes += 1 + child.getChildren().size() * 2;
        assertTrue(nodes > 4000, "nodes in the tree: " + nodes);

        var loads = new long[RUNS];
        var unloads = new long[RUNS];
        for (int i = 0; i < WARM_UP + RUNS; i++) {
            sim.ledger.endOperation();
            sim.ledger.beginOperation();
            long start = System.nanoTime();
            var marks = precedence.begin("Cost");
            long begun = System.nanoTime();
            var target = sim.plugin("Cost");
            twentyCommands(target, 100 + i);
            long registered = System.nanoTime();
            var outcome = precedence.apply(marks, target);
            long applied = System.nanoTime();
            assertEquals(0, outcome.yielded().size());
            var result = cleaner.unload(target);
            long unloaded = System.nanoTime();
            result.close();
            sim.unlist(target);
            assertEquals(60 * 20 * 2 + 100 * 2, countRoots(sim, 60 + 1 - 1) - 0, "the tree is back to what it was");
            if (i >= WARM_UP) {
                loads[i - WARM_UP] = (begun - start) + (applied - registered);
                unloads[i - WARM_UP] = unloaded - applied;
            }
        }
        System.out.printf("cost: load quiet %.3f ms median %.3f ms, unload quiet %.3f ms median %.3f ms%n",
            quiet(loads) / 1e6, median(loads) / 1e6, quiet(unloads) / 1e6, median(unloads) / 1e6);
        assertTrue(quiet(unloads) < 10_000_000L, "unload ns: " + quiet(unloads));
        assertTrue(quiet(loads) < 5_000_000L, "load ns: " + quiet(loads));
    }

    private static int countRoots(Sim sim, int ignored) {
        return sim.nms.getRoot().getChildren().size() - bukkitDefaults(sim);
    }

    /** The command map's own commands that the Sim has before any plugin. */
    private static int bukkitDefaults(Sim sim) {
        int count = 0;
        for (var child : sim.nms.getRoot().getChildren()) {
            var name = child.getName();
            if (name.startsWith("bukkit:") || name.equals("timings")) count++;
        }
        return count;
    }
}
