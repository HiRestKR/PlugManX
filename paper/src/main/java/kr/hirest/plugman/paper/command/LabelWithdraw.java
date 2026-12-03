package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;

/**
 * Takes out of the tree what the running operation put where a plugin had something before it, so that the new instance
 * meets free labels; see {@link CommandPrecedence#begin}. Main thread only.
 */
final class LabelWithdraw {
    private final CommandSurface surface;
    private final CommandLedger ledger;

    LabelWithdraw(CommandSurface surface, CommandLedger ledger) {
        this.surface = surface;
        this.ledger = ledger;
    }

    /** @param own nodes of the plugin's own that stay, by label */
    void run(CommandMarks marks, String pluginName, Map<String, CommandNode<CommandSourceStack>> own) {
        var root = surface.root();
        snapshot(pluginName).ifPresent(snapshot -> {
            var labels = new LinkedHashSet<>(snapshot.owned());
            labels.addAll(snapshot.aliases());
            for (var label : labels) {
                if (label.indexOf(':') >= 0) continue;
                var node = root.getChild(label);
                if (node == null || !ledger.isPlaced(node) || own.get(label) == node) continue;
                root.removeCommand(label);
                marks.withdrew(label);
            }
        });
        for (var rebuilt : ledger.rebuiltOf(pluginName)) {
            var name = rebuilt.node().getName();
            if (rebuilt.parent().getChild(name) != rebuilt.node()) continue;
            rebuilt.parent().removeCommand(name);
            if (rebuilt.parent() == root) marks.withdrew(name);
        }
    }

    /** What the plugin had before the operation, on the tree that is live now. */
    Optional<CommandLedger.Snapshot> snapshot(String name) {
        return ledger.recall(name).filter(s -> s.dispatcher() == surface.dispatcher());
    }
}
