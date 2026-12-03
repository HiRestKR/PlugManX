package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the commands that other plugins merged below a node of the target when that node goes. A child that the
 * target made and that must stay for them is replaced by a node without any code of the target; the foreign part of a
 * root that is removed is put below whatever its label holds afterwards ({@link #graft}). A node keeps its requirement for ever (Brigadier never replaces it in a merge), so
 * clearing the command alone would leave the old instance deciding who may use the commands of the others.
 *
 * <p>The new node has the same name, no requirement of the target (so it is open to everybody, as a node that the
 * others had made alone would be), a command only when it is not the target's, and exactly the children that are not
 * the target's: the same child objects. Nodes that redirect to the old node cannot be re-pointed, the field is final;
 * the caller reports the old node as gone so that they are found. Main thread only.
 */
final class NodeRebuild {
    private NodeRebuild() {
    }

    /**
     * The replacement, or null when the node cannot be rebuilt: it redirects, or it is an argument whose type the
     * target defined.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static CommandNode<CommandSourceStack> rebuild(CommandNode<CommandSourceStack> old, NodePass pass) {
        if (old.getRedirect() != null || old.getRedirectModifier() != null) return null;
        ArgumentBuilder<CommandSourceStack, ?> builder;
        if (old instanceof LiteralCommandNode<CommandSourceStack> literal) {
            builder = LiteralArgumentBuilder.literal(literal.getLiteral());
        } else if (old instanceof ArgumentCommandNode<CommandSourceStack, ?> argument) {
            if (pass.owned(argument.getType())) return null;
            var required = RequiredArgumentBuilder.<CommandSourceStack, Object>argument(argument.getName(), (ArgumentType) argument.getType());
            var suggestions = argument.getCustomSuggestions();
            if (suggestions != null && !pass.owned(suggestions)) required.suggests(suggestions);
            builder = required;
        } else {
            return null;
        }
        if (!pass.owned(old.getRequirement())) builder.requires(old.getRequirement());
        if (old.getCommand() != null && !pass.owned(old.getCommand())) builder.executes(old.getCommand());
        CommandNode<CommandSourceStack> fresh = builder.build();
        for (var child : old.getChildren()) {
            var below = pass.summary(child);
            if (!below.anyOwned() || below.foreignExec()) fresh.addChild(child);
        }
        return fresh;
    }

    /**
     * For a root of the target that is removed although other plugins merged commands into it: what must stay
     * reachable under its label, or null when there is nothing. The children are the same objects.
     */
    static OperationNodes.Graft foreignPart(String plugin, CommandNode<CommandSourceStack> old, NodePass pass) {
        var children = new ArrayList<CommandNode<CommandSourceStack>>();
        for (var child : old.getChildren()) if (pass.holdsForeignCommand(child)) children.add(child);
        var command = pass.foreign(old.getCommand()) ? old.getCommand() : null;
        return children.isEmpty() && command == null ? null : new OperationNodes.Graft(plugin, old.getName(), command, children);
    }

    /**
     * Makes sure that the kept commands are below their label: on the node that is there now (the one that the label
     * was restored to, or the new instance's own), else on a new literal without any code, which counts as restored.
     */
    static void graft(CommandSurface surface, CommandLedger ledger, List<OperationNodes.Graft> grafts) {
        if (grafts.isEmpty()) return;
        var root = surface.root();
        // whoever made a kept command may have been unloaded since, in the same operation: then it is not kept any more
        var live = new NodeOwner(surface).pass(NodeOwner.nobody());
        for (var graft : grafts) {
            var children = new ArrayList<CommandNode<CommandSourceStack>>();
            for (var child : graft.children()) if (live.holdsForeignCommand(child)) children.add(child);
            var command = live.foreign(graft.command()) ? graft.command() : null;
            var now = root.getChild(graft.label());
            if (now == null) {
                if (children.isEmpty() && command == null) continue;
                now = LiteralArgumentBuilder.<CommandSourceStack>literal(graft.label()).build();
                if (command != null) surface.setCommand(now, command);
                root.addChild(now);
                ledger.markRestored(now);
            }
            for (var child : children) if (now.getChild(child.getName()) != child) now.addChild(child);
        }
    }

    /**
     * Puts {@code fresh} where {@code old} is under {@code parent}. Below the root the order of the children is kept,
     * because Brigadier tries argument nodes in that order.
     */
    static void replace(CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> old, CommandNode<CommandSourceStack> fresh) {
        var later = new ArrayList<CommandNode<CommandSourceStack>>();
        if (!(parent instanceof RootCommandNode)) {
            boolean after = false;
            for (var child : parent.getChildren()) {
                if (after) later.add(child);
                if (child == old) after = true;
            }
        }
        parent.removeCommand(old.getName());
        for (var child : later) parent.removeCommand(child.getName());
        parent.addChild(fresh);
        for (var child : later) parent.addChild(child);
    }

    /**
     * In a load that follows the unload: where the new instance made its own node in the place of a rebuilt one that
     * was withdrawn, the children of others move over, the same objects; where it made none, the rebuilt node goes back.
     */
    static void regraft(CommandSurface surface, List<OperationNodes.Rebuilt> withdrawn) {
        if (withdrawn.isEmpty()) return;
        var live = new NodeOwner(surface).pass(NodeOwner.nobody());
        for (var rebuilt : withdrawn) {
            var node = rebuilt.node();
            var now = rebuilt.parent().getChild(node.getName());
            if (now == null) rebuilt.parent().addChild(node);
            else if (now != node) for (var child : List.copyOf(node.getChildren())) if (live.holdsForeignCommand(child)) now.addChild(child);
        }
    }

    /**
     * For a node that cannot be rebuilt: takes the target's requirement and command off it. Its modifier, argument
     * type or suggestions stay; the caller reports the node.
     */
    static void strip(CommandSurface surface, CommandNode<CommandSourceStack> node, NodePass pass) {
        if (pass.owned(node.getRequirement())) node.requirement = NodeOwner.openRequirement();
        if (pass.owned(node.getCommand())) surface.setCommand(node, null);
    }
}
