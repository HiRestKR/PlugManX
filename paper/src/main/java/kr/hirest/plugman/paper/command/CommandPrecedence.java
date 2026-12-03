package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Decides, after a plugin was loaded, which labels it keeps (contract rule 11). Reverts only: it puts the node that was
 * at a label before the load back, as the same object, and never touches another plugin's node otherwise.
 *
 * <ul>
 *   <li>A command that a merge wrote over a node of somebody else is written back from the marks. Over an untouched
 *       root of the server it stays, as at server start, and the unload writes the server's command back.</li>
 *   <li>A commands.yml alias or a node of another loaded plugin is put back: a new plugin never takes a label owned by
 *       another live plugin and keeps {@code ns:label}. So is a node whose owner cannot be told. Who leaves which label
 *       to whom is kept by name ({@link YieldRules}), because a data reload registers all plugins again and lets the
 *       later one win; {@link #afterDataReload} undoes that.</li>
 *   <li>A vanilla or server label stays overridden, as at server start; the displaced node goes to the ledger, so that
 *       the unload gives it back.</li>
 *   <li>Within one operation that unloaded the plugin first (a reload, a bundle, or the rollback of one) the plugin gets
 *       every plain label it held before the operation, decided by label: whatever the operation put there since, a
 *       restored copy of another plugin's twin or a node that another member of the bundle just loaded, is withdrawn.
 *       Labels where it was shadowed stay shadowed. A fresh load has no such snapshot. Labels the new version adds
 *       follow the rules above. {@link #settle} then gives labels that still sit on a copy the best twin of the end
 *       state.</li>
 *   <li>commands.yml aliases whose targets the load made available are registered ({@link AliasRegistrar}).</li>
 *   <li>A label that is empty after the load is filled again only when the load is known to have emptied it: other
 *       plugins may change their own labels while a plugin is enabling, and that is theirs to decide.</li>
 * </ul>
 * The engine calls {@code ledger.beginOperation()} first; without it a reload degrades to a fresh load. Main thread only.
 */
public final class CommandPrecedence {
    /**
     * {@code yielded}: labels where the target gave way (reported as displaced); {@code overridden}: server labels it
     * took, recorded in the ledger; {@code kept}: labels it held before the operation and took back; {@code restored}:
     * labels it did not claim again that got their node back; {@code aliases}: commands.yml aliases registered;
     * {@code overwritten}: nodes of others whose command a merge had replaced and that got it back; {@code residues}:
     * what could not be written back, and labels of others that are empty now for a reason that is not known.
     */
    public record Outcome(List<String> yielded, List<String> overridden, List<String> kept, List<String> restored,
                          List<String> aliases, List<String> overwritten, List<Reason> residues) {
        private static final String DISPLACED = MessageKey.CLEAN_DISPLACED_LABELS.path().substring("clean.".length());

        /** The count for {@code LoadedPlugin.displaced}; zero is left out. */
        public List<CleanCount> displaced() {
            return displaced(yielded.size());
        }

        /** That many labels where a plugin gave way. */
        public static List<CleanCount> displaced(int labels) {
            return labels == 0 ? List.of() : List.of(new CleanCount(DISPLACED, labels));
        }
    }

    /** {@code labels} got the node of the plugin they were yielded to back; {@code resend} when clients must get the tree again. */
    public record Reapplied(List<String> labels, boolean resend) {
    }

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final NodeOwner owner;
    private final LabelRestorer restorer;
    private final AliasRegistrar aliases;
    private final YieldRules yields;
    private final LabelWithdraw withdraw;

    public CommandPrecedence(CommandSurface surface, CommandLedger ledger) {
        this.surface = surface;
        this.ledger = ledger;
        this.owner = new NodeOwner(surface);
        this.restorer = new LabelRestorer(surface, owner, ledger);
        this.aliases = new AliasRegistrar(surface, ledger, owner);
        this.yields = new YieldRules(surface, ledger, owner, restorer);
        this.withdraw = new LabelWithdraw(surface, ledger);
    }

    /**
     * Load step 1, before anything of the new instance exists. Takes the marks, then withdraws what this operation put
     * where the plugin had something before it: the copies its own unload restored on its plain labels and on the
     * labels of its aliases, a node that another member of the bundle loaded there meanwhile, and the nodes that the
     * unload built in place of nodes that had to stay. So the new instance meets free labels, makes its own nodes, and
     * its aliases register. A failed load puts the withdrawn nodes back.
     */
    public CommandMarks begin(String pluginName) {
        var marks = CommandMarks.take(surface);
        withdraw.run(marks, pluginName, Map.of());
        return marks;
    }

    /** A data reload replaced the tree of {@code marks}: rule 11 for what the target holds on the new one. Returns where it gave way. */
    List<String> afterReload(CommandMarks marks, CommandTarget target) {
        return yields.afterEnableReload(marks, target, ledger.recall(target.meta().getName()).orElse(null));
    }

    /**
     * Load step 13, after the COMMANDS events: puts back what the target must not have taken. When a data reload replaced
     * the dispatcher since the marks were taken, the server has delivered COMMANDS itself: the marks only say who held
     * which label, and rule 11 and the remembered yields are applied to the new tree.
     */
    public Outcome apply(CommandMarks marks, CommandTarget target) {
        var yielded = new ArrayList<String>();
        var overridden = new ArrayList<String>();
        var kept = new ArrayList<String>();
        var residues = new ArrayList<Reason>();
        var unclaimed = new LinkedHashMap<String, CommandNode<CommandSourceStack>>();
        var touched = new LinkedHashSet<String>();
        var name = target.meta().getName();
        ledger.yieldTable().loaded(name);
        if (marks.dispatcher() != surface.dispatcher()) {
            yielded.addAll(afterReload(marks, target));
            return new Outcome(yielded, overridden, kept, List.of(), List.of(), List.of(), residues);
        }
        var pass = owner.pass(target);
        var operation = ledger.operationNodes();
        var prior = snapshot(name);
        // a fresh plugin's command stays on an untouched root of the server; a reloaded one's exactly where its unload
        // in this operation took it off, so that it neither loses nor gains a label
        var reverted = marks.revertCommands(surface, target, (node, before) -> prior.isPresent()
            ? operation.wasUncommanded(name, node) : ServerNodes.untouchedRoot(node, before, marks, pass));
        for (var node : reverted.failed()) residues.add(overwritten(node, pass));
        for (var stays : reverted.kept()) {
            if (!ServerNodes.untouchedRoot(stays.node(), stays.before(), marks, pass)) continue;
            ledger.recordOverride(target.meta(), stays.node(), stays.before(), surface.dispatcher());
            overridden.add(stays.node().getName());
        }
        NodeRebuild.regraft(surface, ledger.rebuiltOf(name));
        var root = surface.root();
        var changed = new ArrayList<String>();
        for (var child : marks.changed(surface)) changed.add(child.getName());
        for (var label : marks.labels()) if (root.getChild(label) == null) changed.add(label);
        for (var label : changed) {
            var before = marks.node(label);
            var now = root.getChild(label);
            if (before == now) continue;
            // also a node without code of the target, when the target's own handlers put it there
            boolean mine = now != null && (pass.classify(now).target() || marks.firedTo(label, now));
            if (mine) {
                touched.add(label);
                ledger.markPlaced(now);
                shadowedBy(label, target, pass);
            }
            if (before == null || ledger.isRebuilt(before)) continue;
            boolean heldBefore = prior.isPresent() && prior.get().held(label) && ledger.isPlaced(before);
            if (now == null) {
                if (heldBefore) unclaimed.put(label, before);
                else if (!mustReturn(pass.classify(before))) continue;
                else if (marks.firedOver(label)) giveWay(label, before, pass.classify(before), target, yielded);
                else residues.add(Reason.of(MessageKey.RESIDUE_COMMAND, label));
            } else if (mine) {
                decide(label, before, now, heldBefore, prior, marks, target, pass.classify(before), yielded, overridden, kept);
            }
        }
        var back = reRestore(unclaimed, target, prior);
        NodeRebuild.graft(surface, ledger, operation.graftsOf(name));
        var registered = aliases.register(target, touched, marks, prior.map(CommandLedger.Snapshot::aliases).orElse(Set.of()));
        return new Outcome(yielded, overridden, kept, back, registered, reverted.labels(), residues);
    }

    /** The target registered {@code ns:label} while another loaded plugin holds {@code label}: it leaves the label to it, also where nothing gave way. */
    private void shadowedBy(String namespaced, CommandTarget target, NodePass pass) {
        int colon = namespaced.indexOf(':');
        if (colon <= 0) return;
        var label = namespaced.substring(colon + 1);
        var plain = surface.root().getChild(label);
        if (plain == null || ledger.isPlaced(plain)) return;
        var holder = pass.ownerByCode(plain);
        if (holder != null && !target.owns(holder)) ledger.recordYield(target.meta().getName(), label, holder.getName());
    }

    void decide(String label, CommandNode<CommandSourceStack> before, CommandNode<CommandSourceStack> now,
                        boolean heldBefore, Optional<CommandLedger.Snapshot> prior, CommandMarks marks, CommandTarget target,
                        NodeOwner.Info info, List<String> yielded, List<String> overridden, List<String> kept) {
        if (info.kind() == NodeOwner.Kind.ALIAS) {
            giveWay(label, before, info, target, yielded);
        } else if (heldBefore) {
            keep(label, before, now, prior.get(), target);
            kept.add(label);
        } else if (prior.isPresent() && prior.get().shadowed().contains(label)) {
            giveWay(label, before, info, target, yielded);
        } else if (ServerNodes.owns(info, label, marks)) {
            ledger.record(new CommandLedger.Displacement(target.meta(), label, now, before, null, surface.dispatcher()));
            overridden.add(label);
        } else {
            // a node of another loaded plugin, or one whose owner cannot be told: never taken
            giveWay(label, before, info, target, yielded);
        }
    }

    /**
     * The plugin took back a label that it held before the operation. Only an original node that an unload had restored
     * is recorded as displaced; a copy is not, because the best twin may be another one when the bundle is complete, and
     * a later plain unload decides it then.
     */
    private void keep(String label, CommandNode<CommandSourceStack> before, CommandNode<CommandSourceStack> now,
                      CommandLedger.Snapshot snapshot, CommandTarget target) {
        var restored = snapshot.restored().get(label);
        if (restored != null && restored.original() && restored.node() == before) {
            ledger.record(new CommandLedger.Displacement(target.meta(), label, now, before, restored.owner(), surface.dispatcher()));
        }
    }

    /** A node of another loaded plugin or a commands.yml alias that the load removed outright must be back. */
    private boolean mustReturn(NodeOwner.Info info) {
        return info.kind() == NodeOwner.Kind.ALIAS || info.relation() == NodeOwner.Relation.OTHER;
    }

    /**
     * Puts the node back, forgets the target's tag on the node that left, and remembers who it yielded to. A copy that
     * this operation placed says nothing lasting about the holder: the end of the operation decides that.
     */
    private void giveWay(String label, CommandNode<CommandSourceStack> before, NodeOwner.Info info, CommandTarget target,
                         List<String> yielded) {
        var taken = surface.root().getChild(label);
        if (taken != null) ledger.untag(taken);
        surface.root().removeCommand(label);
        surface.root().addChild(before);
        yielded.add(label);
        if (info.owner() != null && !ledger.isPlaced(before)) ledger.recordYield(target.meta().getName(), label, info.owner().getName());
    }

    /** Withdrawn nodes that the new instance did not claim go back where they were; the snapshot learns the new nodes. */
    private List<String> reRestore(Map<String, CommandNode<CommandSourceStack>> unclaimed, CommandTarget target,
                                   Optional<CommandLedger.Snapshot> prior) {
        var back = new ArrayList<String>();
        var nodes = new LinkedHashMap<String, CommandLedger.Restored>();
        unclaimed.forEach((label, withdrawn) -> {
            if (surface.root().getChild(label) != null) return;
            var previous = prior.get().restored().get(label);
            if (previous != null && previous.node() == withdrawn) {
                restorer.restoreLike(label, target, previous).ifPresent(restored -> {
                    nodes.put(label, restored);
                    ledger.markRestored(restored.node());
                });
            } else {
                surface.root().addChild(withdrawn);
            }
            back.add(label);
        });
        prior.ifPresent(s -> ledger.remember(s.withRestored(nodes)));
        return back;
    }

    /**
     * After a data reload, whatever its cause. The server registered every plugin's commands again in handler order, so
     * a plugin that left a label to another one may have taken it back, and the new tree has none of the ledger's
     * nodes: the displacements and tags are dropped, the yields are applied. A commands.yml alias that a load had
     * registered and whose target the new tree does not have goes, as it does when an unload takes its target. When
     * any label changed, the server's resend (it comes before the reload event) was wrong: the engine sends the
     * commands once more.
     */
    public Reapplied afterDataReload() {
        ledger.clear();
        var labels = new ArrayList<>(yields.reapply());
        var nobody = NodeOwner.nobody();
        for (var dead : aliases.removeDead(nobody, java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), null)) {
            restorer.restore(dead.label(), nobody);
            labels.add(dead.label());
        }
        return new Reapplied(labels, !labels.isEmpty());
    }

    /**
     * End of an operation, before the resend: a plain label that still sits on a copy that an unload of this operation
     * placed gets the best twin of the final state, which may be a plugin that was down when the copy was made; then
     * the yields of the operation's plugins are taken from the tree. Returns the labels changed.
     */
    public List<String> settle() {
        var labels = restorer.settleCopies();
        yields.recompute();
        return labels;
    }

    private Reason overwritten(CommandNode<?> node, NodePass pass) {
        var command = node.getCommand();
        var plugin = command == null ? null : pass.pluginOwning(command);
        return Reason.of(MessageKey.RESIDUE_COMMAND_OVERWRITTEN, node.getName(), plugin == null ? "-" : plugin.getName());
    }

    /** What the plugin had before the operation, on the tree that is live now. */
    Optional<CommandLedger.Snapshot> snapshot(String name) {
        return withdraw.snapshot(name);
    }
}
