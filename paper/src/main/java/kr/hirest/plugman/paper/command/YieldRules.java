package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps contract rule 11 true across data reloads. The server registers every plugin's commands again after a data
 * reload, in handler order, so a plugin that had left a label to another one may hold it afterwards. The yield table
 * says, by name, who leaves which label to whom; it is computed from the tree when an operation ends
 * ({@link #recompute}) and applied to the new tree after a data reload ({@link #reapply}). Main thread only.
 */
final class YieldRules {
    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final NodeOwner owner;
    private final LabelRestorer restorer;

    YieldRules(CommandSurface surface, CommandLedger ledger, NodeOwner owner, LabelRestorer restorer) {
        this.surface = surface;
        this.ledger = ledger;
        this.owner = owner;
        this.restorer = restorer;
    }

    /**
     * End of an operation: for every plugin that the operation unloaded or loaded, and every plugin it shares a label
     * with, the yields are what the tree says now: a plugin that has {@code ns:label} while another loaded plugin holds
     * {@code label} leaves it to that plugin. That covers a command that gave way, an alias that was denied and a label
     * that a plugin took back in a reload. Older entries of these plugins are replaced; entries between two plugins
     * that the operation did not touch stay as they are.
     */
    void recompute() {
        var table = ledger.yieldTable();
        var touched = table.touched();
        if (touched.isEmpty()) return;
        var root = surface.root();
        var pass = owner.pass(NodeOwner.nobody());
        var fresh = new ArrayList<CommandLedger.Yield>();
        for (var node : root.getChildren()) {
            var name = node.getName();
            int colon = name.indexOf(':');
            if (colon <= 0) continue;
            var label = name.substring(colon + 1);
            var plain = root.getChild(label);
            if (plain == null) continue;
            var yielder = pass.ownerByCode(node);
            if (yielder == null) continue;
            var holder = pass.ownerByCode(plain);
            if (holder == null || holder == yielder) continue;
            if (!touched.contains(YieldTable.key(yielder.getName())) && !touched.contains(YieldTable.key(holder.getName()))) continue;
            if (fresh.stream().noneMatch(y -> y.plugin().equals(yielder.getName()) && y.label().equals(label))) {
                fresh.add(new CommandLedger.Yield(yielder.getName(), label, holder.getName()));
            }
        }
        table.replace(y -> touched.contains(YieldTable.key(y.plugin())) || touched.contains(YieldTable.key(y.holder())), fresh);
    }

    /**
     * Applies the table to the current tree: where a plugin holds a label that it leaves to another loaded plugin, that
     * plugin's namespaced twin is put on the label. Returns the labels that changed.
     */
    List<String> reapply() {
        var root = surface.root();
        var labels = new ArrayList<String>();
        for (var yield : ledger.yields()) {
            var holder = plugin(yield.holder());
            var yielder = plugin(yield.plugin());
            if (holder == null || yielder == null) continue;
            var node = root.getChild(yield.label());
            if (node != null && owner.ownerOf(node) != yielder) continue;
            if (give(yield.label(), node, holder)) labels.add(yield.label());
        }
        return labels;
    }

    /**
     * For a plugin that caused a data reload while it was loading: the server has delivered COMMANDS itself, on a new
     * tree and in handler order, where the plugin comes last and wins. Rule 11 is applied from what the old tree said:
     * a plain label that a commands.yml alias or another loaded plugin held before the load goes back to it, unless the
     * plugin itself held it before the operation ({@code prior}). Then the table is applied. Returns the labels where
     * the plugin gave way.
     */
    List<String> afterEnableReload(CommandMarks marks, CommandTarget target, CommandLedger.Snapshot prior) {
        var root = surface.root();
        var pass = owner.pass(target);
        var yielded = new ArrayList<String>();
        for (var now : List.copyOf(root.getChildren())) {
            var label = now.getName();
            var before = marks.node(label);
            if (before == null || label.indexOf(':') >= 0 || (prior != null && prior.held(label))) continue;
            if (!pass.classify(now).target()) continue;
            var info = pass.classify(before);
            if (info.kind() == NodeOwner.Kind.ALIAS) {
                if (restorer.place(before, label) != null) yielded.add(label);
            } else if (info.owner() != null && give(label, now, info.owner())) {
                ledger.recordYield(target.meta().getName(), label, info.owner().getName());
                yielded.add(label);
            }
        }
        for (var label : reapply()) if (!yielded.contains(label)) yielded.add(label);
        return yielded;
    }

    /** Puts the holder's namespaced twin on the label; {@code node} is what is there now, or null. */
    private boolean give(String label, CommandNode<CommandSourceStack> node, Plugin holder) {
        var twin = twinOf(holder, label);
        if (twin == null) return false;
        var root = surface.root();
        if (node != null) root.removeCommand(label);
        if (restorer.place(twin, label) != null) return true;
        if (node != null) root.addChild(node);
        return false;
    }

    private CommandNode<CommandSourceStack> twinOf(Plugin holder, String label) {
        for (var node : surface.root().getChildren()) {
            int colon = node.getName().indexOf(':');
            if (colon > 0 && node.getName().substring(colon + 1).equals(label) && owner.ownerOf(node) == holder) return node;
        }
        return null;
    }

    private Plugin plugin(String name) {
        for (var plugin : surface.plugins()) if (plugin.getName().equalsIgnoreCase(name)) return plugin;
        return null;
    }
}
