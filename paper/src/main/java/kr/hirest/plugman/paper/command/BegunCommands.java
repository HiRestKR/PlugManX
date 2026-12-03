package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The commands of a plugin between the two phases of its load (K30). {@link #pause} leaves the tree as if the plugin had
 * loaded with what it registered so far: its nodes follow rule 11 among each other and with everybody else's, and what
 * was withdrawn for it is back. {@link #resume} takes the marks again, so that what other plugins did in between is
 * theirs, and leaves out what the plugin itself added before. Main thread only.
 */
public final class BegunCommands {
    /**
     * @param marks   the marks of the first phase
     * @param own     the root nodes of the plugin, by label
     * @param added   every node that the first phase added anywhere in the tree
     * @param yielded labels where the plugin gave way
     */
    public record Begun(CommandMarks marks, Map<String, CommandNode<CommandSourceStack>> own, Set<CommandNode<?>> added, List<String> yielded) {
    }

    /** {@code yielded}: labels where the plugin gave way before the second phase. */
    public record Resumed(CommandMarks marks, List<String> yielded) {
    }

    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final CommandPrecedence precedence;
    private final NodeOwner owner;
    private final LabelWithdraw withdraw;

    public BegunCommands(CommandSurface surface, CommandLedger ledger, CommandPrecedence precedence) {
        this.surface = surface;
        this.ledger = ledger;
        this.precedence = precedence;
        this.owner = new NodeOwner(surface);
        this.withdraw = new LabelWithdraw(surface, ledger);
    }

    /** End of the first phase. After a data reload inside it the server delivered everything itself, and {@link #resume} sorts it out. */
    public Begun pause(CommandMarks marks, CommandTarget target) {
        var own = new LinkedHashMap<String, CommandNode<CommandSourceStack>>();
        var yielded = new ArrayList<String>();
        if (marks.dispatcher() != surface.dispatcher()) return new Begun(marks, own, Set.of(), yielded);
        var name = target.meta().getName();
        var root = surface.root();
        for (var label : marks.withdrawnLabels()) {
            if (root.getChild(label) == null && marks.node(label) != null) root.addChild(marks.node(label));
        }
        for (var rebuilt : ledger.rebuiltOf(name)) {
            if (rebuilt.parent().getChild(rebuilt.node().getName()) == null) rebuilt.parent().addChild(rebuilt.node());
        }
        var pass = owner.pass(target);
        var prior = precedence.snapshot(name);
        for (var entry : pass.classifyAll(marks.changed(surface))) {
            var now = entry.node;
            var label = now.getName();
            var before = marks.node(label);
            if (!entry.info.target() && !marks.firedTo(label, now)) continue;
            ledger.markPlaced(now);
            ledger.operationNodes().begun(name, now, before);
            if (before != null && !ledger.isRebuilt(before)) {
                var held = prior.isPresent() && prior.get().held(label) && ledger.isPlaced(before);
                precedence.decide(label, before, now, held, prior, marks, target, pass.classify(before), yielded, new ArrayList<>(), new ArrayList<>());
            }
            if (root.getChild(label) == now) own.put(label, now);
        }
        return new Begun(marks, own, marks.addedNodes(surface), yielded);
    }

    /** Start of the second phase: new marks, without what the first one added, and the withdraw of {@link CommandPrecedence#begin}. */
    public Resumed resume(Begun begun, CommandTarget target) {
        var name = target.meta().getName();
        var first = begun.marks();
        var same = first.dispatcher() == surface.dispatcher();
        var yielded = new ArrayList<>(begun.yielded());
        // somebody reloaded the data: on the new tree the plugin may hold labels that it must not take
        if (!same) yielded.addAll(precedence.afterReload(first, target));
        var marks = CommandMarks.take(surface);
        var pass = owner.pass(target);
        for (var entry : pass.classifyAll(same ? first.changed(surface) : List.copyOf(surface.root().getChildren()))) {
            var now = entry.node;
            var label = now.getName();
            var added = begun.added().contains(now) && entry.info.relation() != NodeOwner.Relation.OTHER;
            if (begun.own().get(label) != now && !entry.info.target() && !added) continue;
            marks.replace(label, now, same ? Optional.ofNullable(alive(first.node(label))) : Optional.empty());
        }
        if (same) marks.carry(first, begun.own(), begun.added(), target, this::alive);
        withdraw.run(marks, name, begun.own());
        return new Resumed(marks, yielded);
    }

    /** A node of another member that was undone since is never put back: what it had covered itself is, or nothing. */
    private CommandNode<CommandSourceStack> alive(CommandNode<CommandSourceStack> before) {
        var node = before;
        while (node != null && ledger.operationNodes().isDead(node)) node = ledger.operationNodes().covered(node);
        return node;
    }
}
