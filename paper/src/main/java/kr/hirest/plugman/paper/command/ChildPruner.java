package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Finds nodes of the target that Brigadier merged into nodes of others: a child whose command, requirement, modifier,
 * suggestions or argument type was defined by the target's loaders, or a code-less child that redirects into a node
 * that was removed. Walks every remaining root node once, always, so that a node redirecting into something removed is
 * reported even when removal has to wait.
 *
 * <p>A child that did not exist before the load (not {@code existedBefore}) is removed with its subtree. When the
 * subtree holds commands of others it must stay: a child that only the target can have made is replaced by a node
 * without the target's code ({@link NodeRebuild}), any other one loses the target's command. A child that existed
 * before keeps its place; its command was written back from the marks. A code-less redirecting child is only reported
 * when the root above it has a known other owner, because it may be that owner's. Changes only when
 * {@code allowRemoval} is true. Main thread only.
 */
final class ChildPruner {
    /** {@code node} replaced a node of the target under {@code parent}. */
    record Replaced(CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> node) {
    }

    /**
     * {@code removed} children were taken out, {@code pending} were found but left (changes not allowed),
     * {@code redirecting} are the roots under which a node still redirects into a removed one, by label, {@code residues} what could
     * only be cleared, {@code replaced} the nodes that were rebuilt, {@code uncommanded} the nodes that stay and lost
     * the target's command.
     */
    record Pruned(int removed, int pending, Map<String, CommandNode<CommandSourceStack>> redirecting, List<Reason> residues, List<Replaced> replaced,
                  List<CommandNode<CommandSourceStack>> uncommanded) {
    }

    private final Set<CommandNode<?>> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<CommandNode<?>, CommandNode<CommandSourceStack>> rebuilt = new IdentityHashMap<>();
    private final CommandSurface surface;
    private final NodePass pass;
    private final Set<CommandNode<?>> gone;
    private final boolean allowRemoval;
    private final Predicate<CommandNode<?>> existedBefore;
    private final Map<String, CommandNode<CommandSourceStack>> redirecting = new LinkedHashMap<>();
    private final List<Reason> residues = new ArrayList<>();
    private final List<Replaced> replaced = new ArrayList<>();
    private final List<CommandNode<CommandSourceStack>> uncommanded = new ArrayList<>();
    private boolean reportOnly;
    private int removed;
    private int pending;

    private ChildPruner(CommandSurface surface, NodePass pass, Set<CommandNode<?>> gone, boolean allowRemoval,
                        Predicate<CommandNode<?>> existedBefore) {
        this.surface = surface;
        this.pass = pass;
        this.gone = gone;
        this.allowRemoval = allowRemoval;
        this.existedBefore = existedBefore;
    }

    /**
     * @param gone        an identity set of the nodes taken out so far; removed and replaced children are added to it
     * @param extraRoots  roots that are not in the tree but hold nodes of others, such as nodes the ledger keeps
     */
    static Pruned prune(CommandSurface surface, NodePass pass, Set<CommandNode<?>> gone, boolean allowRemoval,
                        Predicate<CommandNode<?>> existedBefore, Collection<CommandNode<CommandSourceStack>> extraRoots) {
        var pruner = new ChildPruner(surface, pass, gone, allowRemoval, existedBefore);
        for (var top : List.copyOf(surface.root().getChildren())) {
            pruner.guarded(top, () -> {
                var below = pass.summary(top);
                if (below.anyOwned() || below.anyRedirect()) pruner.walkTop(top);
            });
        }
        for (var extra : extraRoots) pruner.guarded(extra, () -> pruner.walkTop(extra));
        return new Pruned(pruner.removed, pruner.pending, pruner.redirecting, pruner.residues, pruner.replaced, pruner.uncommanded);
    }

    /** A root that throws is named and left as far as it was not walked; the others go on. */
    private void guarded(CommandNode<CommandSourceStack> top, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError e) {
            if (!pass.broken().containsKey(top.getName())) residues.add(CommandCleaner.broken(top.getName(), e));
        }
    }

    private void walkTop(CommandNode<CommandSourceStack> top) {
        reportOnly = pass.classify(top).owner() != null;
        walk(top, top);
    }

    private boolean ownedChild(CommandNode<CommandSourceStack> child) {
        if (NodeOwner.ownCode(child, pass.target())) return true;
        var redirect = child.getRedirect();
        return !reportOnly && redirect != null && pass.codeless(child) && (gone.contains(redirect) || pass.created(redirect));
    }

    private void walk(CommandNode<CommandSourceStack> node, CommandNode<CommandSourceStack> top) {
        if (!seen.add(node)) return;
        var redirect = node.getRedirect();
        if (redirect != null && gone.contains(redirect)) redirecting.putIfAbsent(top.getName(), top);
        List<CommandNode<CommandSourceStack>> found = null;
        for (var child : node.getChildren()) {
            if (!ownedChild(child) || existedBefore.test(child)) {
                var below = pass.summary(child);
                if (below.anyOwned() || below.anyRedirect()) walk(child, top);
            } else (found == null ? found = new ArrayList<>() : found).add(child);
        }
        if (found == null) return;
        for (var child : found) {
            if (!allowRemoval) {
                pending++;
            } else if (pass.summary(child).foreignExec()) {
                walk(keep(node, child), top);
            } else {
                node.removeCommand(child.getName());
                gone.add(child);
                removed++;
            }
        }
    }

    /** The child stays for the commands of others below it, without code of the target. Returns the node that is there now. */
    private CommandNode<CommandSourceStack> keep(CommandNode<CommandSourceStack> parent, CommandNode<CommandSourceStack> child) {
        if (!pass.created(child)) {
            // somebody else's node, or one that cannot be told from it: the target's command on it is dead code and goes
            if (pass.owned(child.getCommand()) && surface.setCommand(child, null)) uncommanded.add(child);
            report(child);
            return child;
        }
        var fresh = rebuilt.get(child);
        if (fresh == null) {
            fresh = NodeRebuild.rebuild(child, pass);
            if (fresh == null) {
                NodeRebuild.strip(surface, child, pass);
                report(child);
                return child;
            }
            rebuilt.put(child, fresh);
        }
        NodeRebuild.replace(parent, child, fresh);
        replaced.add(new Replaced(parent, fresh));
        gone.add(child);
        return fresh;
    }

    private void report(CommandNode<CommandSourceStack> child) {
        var owner = pass.rootOwner(child);
        if (owner == null) owner = pass.belowOwner(child);
        residues.add(Reason.of(MessageKey.RESIDUE_COMMAND_OVERWRITTEN, child.getName(), owner == null ? "-" : owner.getName()));
    }
}
