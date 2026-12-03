package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.bukkit.BukkitCommandNode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Gives a root node that stays its own command back when the target's command sits on it: a merge replaces the command
 * of the existing node and nothing else. Sources, in order: the override that a load recorded, a Bukkit command's own
 * node (a new server-made command for the same Bukkit command), the twin that the server or the owner registered next
 * to it ({@code minecraft:label} or the owner's {@code ns:label}, a copy that still holds the original command). The
 * twin must be the same registration for certain: the same requirement object and the same owner. Without any of
 * these the command is cleared and the node is reported. The node is remembered for the rest of the operation: a
 * reload of the plugin puts its command there again, so that it has what it had. Main thread only.
 */
final class CommandWriteBack {
    private static final String MINECRAFT = "minecraft:";

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private Map<String, List<CommandNode<CommandSourceStack>>> twins;

    CommandWriteBack(CommandSurface surface, CommandLedger ledger) {
        this.surface = surface;
        this.ledger = ledger;
    }

    /** Undoes what a load of the target left on server nodes on purpose. Run before the tree is classified. */
    void undoOverrides(CommandTarget target) {
        for (var entry : ledger.takeOverrides(target.meta())) {
            if (entry.dispatcher() != surface.dispatcher()) continue;
            var now = entry.node().getCommand();
            if (now == null || !target.classOwned(now) || !surface.setCommand(entry.node(), entry.before())) continue;
            ledger.operationNodes().uncommanded(target.meta().getName(), entry.node());
        }
    }

    /** Takes the target's command off a root that stays. Returns what to report, or null when the original is back. */
    Reason restore(CommandNode<CommandSourceStack> node, NodeOwner.Info info, NodePass pass) {
        ledger.operationNodes().uncommanded(pass.target().meta().getName(), node);
        Object original = null;
        boolean known = false;
        if (info.command() != null) {
            original = BukkitCommandNode.of(node.getName(), info.command()).getCommand();
            known = true;
        } else {
            var twin = twin(node, info, pass);
            if (twin != null) {
                original = twin.getCommand();
                known = true;
            }
        }
        if (surface.setCommand(node, original) && known) return null;
        var owner = info.owner() != null ? info.owner() : pass.belowOwner(node);
        return Reason.of(MessageKey.RESIDUE_COMMAND_OVERWRITTEN, node.getName(), owner == null ? "-" : owner.getName());
    }

    private CommandNode<CommandSourceStack> twin(CommandNode<CommandSourceStack> node, NodeOwner.Info info, NodePass pass) {
        var name = node.getName();
        int colon = name.indexOf(':');
        List<CommandNode<CommandSourceStack>> candidates;
        if (colon > 0) {
            var plain = surface.root().getChild(name.substring(colon + 1));
            candidates = plain == null ? List.of() : List.of(plain);
        } else {
            if (twins == null) index();
            candidates = twins.getOrDefault(name, List.of());
        }
        for (var candidate : candidates) {
            if (candidate == node || candidate.getRequirement() != node.getRequirement()) continue;
            if (pass.owned(candidate.getCommand()) || !sameOrigin(node, info, candidate, pass)) continue;
            return candidate;
        }
        return null;
    }

    /** True when both nodes are for certain copies of one registration. */
    private boolean sameOrigin(CommandNode<CommandSourceStack> node, NodeOwner.Info info, CommandNode<CommandSourceStack> twin, NodePass pass) {
        var other = pass.identity(twin);
        if (info.meta() != null) return other != null && other.meta() == info.meta();
        if (other != null) return false;
        if (info.owner() != null) {
            return !NodeOwner.defaultRequirement(node.getRequirement()) && pass.rootOwner(twin) == info.owner();
        }
        return twin.getName().equals(MINECRAFT + node.getName()) || node.getName().equals(MINECRAFT + twin.getName());
    }

    private void index() {
        twins = new HashMap<>();
        for (var node : surface.root().getChildren()) {
            var name = node.getName();
            int colon = name.indexOf(':');
            if (colon > 0) twins.computeIfAbsent(name.substring(colon + 1), k -> new ArrayList<>()).add(node);
        }
    }
}
