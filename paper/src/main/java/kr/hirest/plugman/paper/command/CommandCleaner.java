package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.minecraft.commands.CommandSourceStack;
import org.bukkit.command.Command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Takes a plugin's commands out of the server's tree and gives its plain labels back to whoever held them before.
 * Works on the server's own root, never on the API mirror, and compares nodes by identity.
 *
 * <p>Steps of an unload, with one classification of the tree shared by all of them: snapshot (owned and shadowed
 * labels), remove every root node owned by the target (aliases, namespaced twins and code-less redirects to them are
 * separate roots, so there is no name rule), clear the command of the target that sits on a node of somebody else,
 * prune merged children, then restore each plain label it owned (after the pruning, so that a twin it had merged into
 * is whole again), relink the ledger where the target sat in the middle of a displacement chain, drop its ledger
 * entries. Nodes of all other owners stay the same objects, except that a restored label gets a node (the displaced
 * original, or a copy of a twin). Main thread only; nothing here throws for a plugin's misbehaviour.
 */
public final class CommandCleaner {
    /** A root node that was removed, with whose it was. */
    public record Removed(String label, CommandNode<CommandSourceStack> node, NodeOwner.Info info) {
    }

    /**
     * {@code removed} holds the removed nodes, and with them the commands and plugins of the old instance: the engine
     * passes the result to {@code HelpTopics.remove}, takes what it needs ({@link #counts}, {@code removedLabels},
     * {@code residues}) and then calls {@link #close}; nothing else may keep it. {@code restored} are plain labels that
     * got a node again, {@code ledgerDropped} the ledger entries that went with the target; {@code prunePending} is
     * true when children were found that could not be pruned because a client tree build was in flight: call
     * {@link #pruneChildren} on a later tick.
     */
    public record Result(CommandLedger.Snapshot snapshot, List<Removed> removed, List<String> removedLabels, List<String> restored,
                         int ledgerDropped, int pruned, boolean prunePending, List<Reason> residues) {
        /** Counts for the unload ticket; zero counts are left out. */
        public List<CleanCount> counts() {
            var out = new ArrayList<CleanCount>();
            if (!removedLabels.isEmpty()) out.add(new CleanCount(CLEAN_COMMANDS, removedLabels.size()));
            if (pruned > 0) out.add(new CleanCount(CLEAN_CHILDREN, pruned));
            if (!restored.isEmpty()) out.add(new CleanCount(CLEAN_LABELS, restored.size()));
            if (ledgerDropped > 0) out.add(new CleanCount(CLEAN_LEDGER, ledgerDropped));
            return out;
        }

        /** Lets go of the old nodes and the objects they point at. */
        public void close() {
            removed.clear();
        }
    }

    private static final String CLEAN_COMMANDS = what(MessageKey.CLEAN_COMMANDS);
    private static final String CLEAN_CHILDREN = what(MessageKey.CLEAN_COMMAND_CHILDREN);
    private static final String CLEAN_LABELS = what(MessageKey.CLEAN_COMMAND_LABELS);
    private static final String CLEAN_LEDGER = what(MessageKey.CLEAN_COMMAND_LEDGER);

    /** {@code CleanCount.what} is the part of the key after {@code clean.}. */
    private static String what(MessageKey key) {
        return key.path().substring("clean.".length());
    }

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final NodeOwner owner;
    private final LabelRestorer restorer;
    private final AliasRegistrar aliases;

    public CommandCleaner(CommandSurface surface, CommandLedger ledger) {
        this.surface = surface;
        this.ledger = ledger;
        this.owner = new NodeOwner(surface);
        this.restorer = new LabelRestorer(surface, owner, ledger);
        this.aliases = new AliasRegistrar(surface, ledger, owner);
    }

    /**
     * The labels whose nodes name the target themselves, by their Bukkit command or their API meta: all that a help topic
     * can be made for. Never looks below a node. Reads only.
     */
    public List<String> namedLabels(CommandTarget target) {
        var pass = owner.pass(target);
        var out = new ArrayList<String>();
        for (var node : surface.root().getChildren()) {
            var info = pass.identity(node);
            if (info != null && info.target() && !ledger.isRestored(node)) out.add(node.getName());
        }
        return out;
    }

    /**
     * The command that held the label before the target took it, or that an unload of this operation had put there; null
     * when none did, or when it is no Bukkit command.
     */
    public Command heldBefore(CommandTarget target, String label) {
        var displaced = ledger.find(target.meta(), label).map(CommandLedger.Displacement::displaced)
            .or(() -> ledger.recall(target.meta().getName()).map(snapshot -> snapshot.restored().get(label)).map(CommandLedger.Restored::node));
        return displaced.map(owner::bukkitCommand).orElse(null);
    }

    /** What the target owns now. Reads only. */
    public CommandLedger.Snapshot snapshot(CommandTarget target) {
        var pass = owner.pass(target);
        return snapshotOf(target, pass.classifyAll(List.copyOf(surface.root().getChildren())));
    }

    private CommandLedger.Snapshot snapshotOf(CommandTarget target, List<NodePass.Classified> infos) {
        var root = surface.root();
        var owned = new LinkedHashSet<String>();
        // a node that an unload of this operation put on a label carries its source's meta, but is no ownership
        for (var entry : infos) {
            if (entry.info.target() && !ledger.isRestored(entry.node)) owned.add(entry.node.getName());
        }
        var shadowed = new LinkedHashSet<String>();
        for (var label : owned) {
            int colon = label.indexOf(':');
            if (colon <= 0) continue;
            var plain = label.substring(colon + 1);
            if (!owned.contains(plain) && root.getChild(plain) != null) shadowed.add(plain);
        }
        return new CommandLedger.Snapshot(target.meta().getName(), owned, shadowed, Map.of(), surface.dispatcher());
    }

    /** Removes the target's commands (step 7 of the unload). Never fails; what it could not clean is in the residues. */
    public Result unload(CommandTarget target) {
        var writeBack = new CommandWriteBack(surface, ledger);
        writeBack.undoOverrides(target);
        var pass = owner.pass(target);
        var residues = new ArrayList<Reason>();
        var gone = identitySet();
        var infos = pass.classifyAll(List.copyOf(surface.root().getChildren()));
        var snapshot = snapshotOf(target, infos);
        var removed = removeOwned(infos, target, pass, gone, residues, writeBack);
        ledger.yieldTable().unloaded(target.meta().getName());
        var pruned = prune(pass, gone, residues, node -> false, ledger.displacedNodes());
        var restoredNodes = new LinkedHashMap<String, CommandLedger.Restored>();
        var session = restorer.session(target);
        restoreLabels(removed, session, restoredNodes, residues);
        // commands.yml aliases that lost a target go too, also one of an alias; their labels are restored like the plugin's own
        var aliasLabels = new LinkedHashSet<String>();
        var taken = new HashSet<String>();
        for (var entry : removed) taken.add(entry.label());
        for (var dead = aliases.removeDead(target, gone, taken); !dead.isEmpty(); dead = aliases.removeDead(target, gone, taken)) {
            for (var alias : dead) {
                aliasLabels.add(alias.label());
                taken.add(alias.label());
            }
            removed.addAll(dead);
            restoreLabels(dead, session, restoredNodes, residues);
        }
        report(session.broken(), residues);
        ledger.aliasNodes().orphan(target.meta());
        NodeRebuild.graft(surface, ledger, ledger.operationNodes().graftsOf(target.meta().getName()));
        int dropped = 0;
        for (var entry : ledger.of(target.meta())) {
            var above = ledger.above(entry);
            if (above.isPresent()) {
                ledger.relink(above.get(), entry);
                dropped++;
            }
        }
        dropped += ledger.dropFor(target.meta());
        var kept = snapshot.withAliases(aliasLabels).withRestored(restoredNodes);
        ledger.remember(kept);
        return result(kept, removed, new ArrayList<>(restoredNodes.keySet()), dropped, pruned, residues);
    }

    /** Every plain label that was taken out and is free gets a node again, also a copy that an earlier unload of this operation had put there. */
    private void restoreLabels(List<Removed> taken, LabelRestorer.Session session, Map<String, CommandLedger.Restored> restoredNodes,
                               List<Reason> residues) {
        for (var gone : taken) {
            var label = gone.label();
            if (label.indexOf(':') >= 0 || surface.root().getChild(label) != null) continue;
            guarded(label, residues, () -> session.restore(label).ifPresent(restored -> {
                restoredNodes.put(label, restored);
                ledger.markRestored(restored.node());
            }));
        }
    }

    /**
     * Undoes a load that failed: writes old commands back onto nodes that a merge overwrote, removes what the target put
     * in the tree, puts the marked nodes back as the same objects where the load had emptied the label, drops the
     * target's ledger entries. Never copies. A label of another plugin that is empty now and that nothing proves the
     * load emptied is left alone and reported: its owner may have taken it out while the target was enabling.
     */
    public Result abandonLoad(CommandTarget target, CommandMarks marks) {
        ledger.operationNodes().died(target.meta().getName());
        var residues = new ArrayList<Reason>();
        for (var node : marks.revertCommands(surface, target).failed()) residues.add(overwritten(node, owner.pass(target)));
        var pass = owner.pass(target);
        var gone = identitySet();
        var infos = pass.classifyAll(List.copyOf(surface.root().getChildren()));
        var snapshot = snapshotOf(target, infos);
        var removed = removeOwned(infos, target, pass, gone, residues, new CommandWriteBack(surface, ledger));
        removed.addAll(aliases.remove(target, gone));
        ledger.yieldTable().unloaded(target.meta().getName());
        // a node that the load took out of the tree comes back below: what the target merged into it before goes as well
        var outside = new ArrayList<>(ledger.displacedNodes());
        for (var label : marks.labels()) if (surface.root().getChild(label) != marks.node(label)) outside.add(marks.node(label));
        var pruned = prune(pass, gone, residues, marks::knows, outside);
        // what an unload of this operation had built in place of the old instance's nodes, and the load withdrew
        for (var rebuilt : ledger.rebuiltOf(target.meta().getName())) {
            if (rebuilt.parent().getChild(rebuilt.node().getName()) == null) rebuilt.parent().addChild(rebuilt.node());
        }
        var taken = new HashSet<String>();
        for (var entry : removed) taken.add(entry.label());
        var back = marks.putBack(surface, taken);
        for (var label : back.unknown()) residues.add(Reason.of(MessageKey.RESIDUE_COMMAND, label));
        NodeRebuild.graft(surface, ledger, ledger.operationNodes().graftsOf(target.meta().getName()));
        int dropped = ledger.dropFor(target.meta());
        return result(snapshot, removed, back.back(), dropped, pruned, residues);
    }

    /** The pruning alone, for the tick after {@code prunePending}. Redirects into nodes removed earlier were reported then. */
    public Result pruneChildren(CommandTarget target) {
        var pass = owner.pass(target);
        var residues = new ArrayList<Reason>();
        var pruned = prune(pass, identitySet(), residues, node -> false, ledger.displacedNodes());
        return result(snapshot(target), List.of(), List.of(), 0, pruned, residues);
    }

    private ChildPruner.Pruned prune(NodePass pass, Set<CommandNode<?>> gone, List<Reason> residues,
                                     Predicate<CommandNode<?>> existedBefore, List<CommandNode<CommandSourceStack>> outside) {
        var pruned = ChildPruner.prune(surface, pass, gone, !surface.buildsInFlight(), existedBefore, outside);
        residues.addAll(pruned.residues());
        var name = pass.target().meta().getName();
        for (var replaced : pruned.replaced()) ledger.recordRebuilt(name, replaced.parent(), replaced.node());
        for (var node : pruned.uncommanded()) ledger.operationNodes().uncommanded(name, node);
        pruned.redirecting().forEach((label, top) -> guarded(label, residues, () -> {
            // what is at the label now; a root that only the ledger keeps is in no tree
            var now = surface.root().getChild(label);
            residues.add(Reason.of(MessageKey.RESIDUE_COMMAND_REDIRECT, label, nameOf(pass.classify(now == null ? top : now).owner())));
        }));
        return pruned;
    }

    /** One node that throws is named and never stops the cleaning of the others. */
    private static void guarded(String label, List<Reason> residues, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError e) {
            residues.add(broken(label, e));
        }
    }

    /** Two passes may meet the same node; it is named once. */
    private static void report(Map<String, Throwable> unreadable, List<Reason> residues) {
        unreadable.forEach((label, cause) -> {
            var reason = broken(label, cause);
            if (!residues.contains(reason)) residues.add(reason);
        });
    }

    static Reason broken(String label, Throwable cause) {
        return Reason.of(MessageKey.RESIDUE_STEP_FAILED, "/" + label, cause.getMessage() == null ? cause.getClass().getName() : cause.getMessage());
    }

    private Result result(CommandLedger.Snapshot snapshot, List<Removed> removed, List<String> restored, int ledgerDropped,
                          ChildPruner.Pruned pruned, List<Reason> residues) {
        var labels = new ArrayList<String>();
        for (var taken : removed) labels.add(taken.label());
        return new Result(snapshot, new ArrayList<>(removed), labels, restored, ledgerDropped, pruned.removed(), pruned.pending() > 0, residues);
    }

    private List<Removed> removeOwned(List<NodePass.Classified> infos, CommandTarget target, NodePass pass,
                                      Set<CommandNode<?>> gone, List<Reason> residues, CommandWriteBack writeBack) {
        var removed = new ArrayList<Removed>();
        report(pass.broken(), residues);
        for (var entry : infos) guarded(entry.node.getName(), residues, () -> removeOwned(entry, target, pass, gone, residues, writeBack, removed));
        return removed;
    }

    private void removeOwned(NodePass.Classified entry, CommandTarget target, NodePass pass, Set<CommandNode<?>> gone, List<Reason> residues,
                             CommandWriteBack writeBack, List<Removed> removed) {
        var root = surface.root();
        var node = entry.node;
        var info = entry.info;
        if (info.target()) {
            root.removeCommand(node.getName());
            ledger.untag(node);
            gone.add(node);
            removed.add(new Removed(node.getName(), node, info));
            // commands that other plugins merged into it stay reachable under the label, without the target's node
            var foreign = NodeRebuild.foreignPart(target.meta().getName(), node, pass);
            if (foreign != null) ledger.operationNodes().graft(foreign);
            return;
        }
        // somebody else's node with the target's code written onto it by a merge: dead code, it must not stay
        var command = node.getCommand();
        if (command != null && target.classOwned(command)) {
            var residue = writeBack.restore(node, info, pass);
            if (residue != null) residues.add(residue);
        }
    }

    private Reason overwritten(CommandNode<?> node, NodePass pass) {
        var command = node.getCommand();
        var plugin = command == null ? null : pass.pluginOwning(command);
        return Reason.of(MessageKey.RESIDUE_COMMAND_OVERWRITTEN, node.getName(), nameOf(plugin));
    }

    /** The plugin's name, or {@code -} for a node that no loaded plugin owns. */
    private static String nameOf(org.bukkit.plugin.Plugin plugin) {
        return plugin == null ? "-" : plugin.getName();
    }

    private static Set<CommandNode<?>> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }
}
