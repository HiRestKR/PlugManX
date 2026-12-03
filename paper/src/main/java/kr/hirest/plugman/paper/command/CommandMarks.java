package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.UnaryOperator;

/**
 * The server's tree at one moment, taken before a load: the root nodes by label (identity) and the command object of
 * every node of the tree, also of those that had none. A failed load puts marked root nodes back as the very same
 * objects; a node whose command a merge replaced by code of the target gets the old command back, on success and on
 * failure. It also remembers which labels the load itself emptied ({@link #withdrew}) and which labels the target's
 * own COMMANDS handlers changed ({@link #noteFired}): only those are put back for certain, because between the two
 * moments other plugins may have changed their own labels. Holds old nodes strongly: drop it when the load is over.
 * Main thread only.
 */
public final class CommandMarks {
    /** A node that keeps the command of the target; {@code before} is the command it had, or null. */
    public record Kept(CommandNode<?> node, Object before) {
    }

    /**
     * {@code labels} are the names of nodes whose command was written back, {@code failed} those that could not be,
     * {@code kept} those that were left with the target's command on purpose.
     */
    public record Reverted(List<String> labels, List<CommandNode<?>> failed, List<Kept> kept) {
    }

    /** {@code back}: labels that have their marked node again; {@code unknown}: marked labels that are empty and that nothing proves the target emptied. */
    public record PutBack(List<String> back, List<String> unknown) {
    }

    private final Object dispatcher;
    private final Map<String, CommandNode<CommandSourceStack>> nodes;
    /** Root nodes in tree order; of use only while nothing of {@link #nodes} was replaced. */
    private final List<CommandNode<CommandSourceStack>> order;
    private final TreeSnapshot tree;
    /** Marks of a second phase: nodes that count as not there, and nodes that count as there, with their command. */
    private final Set<CommandNode<?>> left = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<CommandNode<?>, Object> extra = new IdentityHashMap<>();
    private boolean replaced;
    private final Set<String> withdrawn = new HashSet<>();
    private final Map<String, CommandNode<CommandSourceStack>> fired = new HashMap<>();

    private CommandMarks(Object dispatcher, Map<String, CommandNode<CommandSourceStack>> nodes, TreeSnapshot tree) {
        this.dispatcher = dispatcher;
        this.nodes = nodes;
        this.order = List.copyOf(nodes.values());
        this.tree = tree;
    }

    public static CommandMarks take(CommandSurface surface) {
        var children = surface.root().getChildren();
        var nodes = LinkedHashMap.<String, CommandNode<CommandSourceStack>>newLinkedHashMap(children.size());
        for (var child : children) nodes.put(child.getName(), child);
        return new CommandMarks(surface.dispatcher(), nodes, TreeSnapshot.take(surface.root()));
    }

    /** The dispatcher that was live when the marks were taken. */
    public Object dispatcher() {
        return dispatcher;
    }

    public Set<String> labels() {
        return Collections.unmodifiableSet(nodes.keySet());
    }

    /** The nodes of all marked labels. */
    Collection<CommandNode<CommandSourceStack>> nodes() {
        return nodes.values();
    }

    /** The node that was at {@code label}, or null. */
    public CommandNode<CommandSourceStack> node(String label) {
        return nodes.get(label);
    }

    /** True when the node was in the tree when the marks were taken, with or without a command. */
    public boolean knows(CommandNode<?> node) {
        return extra.containsKey(node) || !left.contains(node) && tree.contains(node);
    }

    /** The load took the marked node of this label out itself, to let the plugin register on a free label. */
    void withdrew(String label) {
        withdrawn.add(label);
    }

    Set<String> withdrawnLabels() {
        return Set.copyOf(withdrawn);
    }

    boolean withdrawn(String label) {
        return withdrawn.contains(label);
    }

    /**
     * A COMMANDS fire for the target alone replaced or removed the node of this label, nobody else ran: {@code left} is
     * what the label held when the fire was over, or null.
     */
    void noteFired(String label, CommandNode<CommandSourceStack> left) {
        fired.put(label, left);
    }

    boolean firedOver(String label) {
        return fired.containsKey(label);
    }

    /** True when {@code node} is what a fire for the target alone left at the label: the target put it there, whatever code it has. */
    boolean firedTo(String label, CommandNode<?> node) {
        return node != null && fired.get(label) == node;
    }

    /** The nodes anywhere in the tree that are not marked; for marks of a first phase. */
    Set<CommandNode<?>> addedNodes(CommandSurface surface) {
        return tree.added(surface.root());
    }

    /** The root nodes that are not the marked one of their label, in tree order. */
    List<CommandNode<CommandSourceStack>> changed(CommandSurface surface) {
        var out = new ArrayList<CommandNode<CommandSourceStack>>();
        var at = 0;
        for (var now : surface.root().getChildren()) {
            if (!replaced && at < order.size() && order.get(at) == now) at++;
            else if (nodes.get(now.getName()) != now) out.add(now);
            else if (!replaced) while (at < order.size() && order.get(at++) != now);
        }
        return out;
    }

    /** Marks of a second phase: {@code own} was put at the label by the plugin itself, over {@code before}. */
    void replace(String label, CommandNode<CommandSourceStack> own, Optional<CommandNode<CommandSourceStack>> before) {
        replaced = true;
        guarded(() -> leave(own));
        nodes.remove(label);
        before.ifPresent(node -> {
            nodes.put(label, node);
            guarded(() -> enter(node));
        });
    }

    /** A node that throws cannot be gone through; what was met before it counts. */
    private static void guarded(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError e) {
            // it is left as it is, and the cleaning names it
        }
    }

    private void leave(CommandNode<CommandSourceStack> node) {
        extra.remove(node);
        left.add(node);
        for (var child : node.getChildren()) leave(child);
    }

    private void enter(CommandNode<CommandSourceStack> node) {
        if (knows(node)) return;
        extra.put(node, node.getCommand());
        for (var child : node.getChildren()) enter(child);
    }

    /** Marks of a second phase: takes over what the first one's marks know of the plugin's own changes. */
    void carry(CommandMarks first, Map<String, CommandNode<CommandSourceStack>> own, Set<CommandNode<?>> added, CommandTarget target,
               UnaryOperator<CommandNode<CommandSourceStack>> alive) {
        for (var node : added) {
            extra.remove(node);
            left.add(node);
        }
        own.keySet().stream().filter(first.withdrawn::contains).forEach(withdrawn::add);
        first.fired.forEach((label, after) -> {
            if (after != null ? own.get(label) == after : !nodes.containsKey(label)) {
                fired.put(label, after);
                var before = after == null ? alive.apply(first.nodes.get(label)) : null;
                if (before != null) {
                    nodes.put(label, before);
                    replaced = true;
                }
            }
        });
        first.tree.changed((node, before) -> {
            var now = node.getCommand();
            if (now != null && target.classOwned(now) && knows(node)) extra.put(node, before);
        });
    }

    /** Writes the old command back onto every marked node whose command is now code of the target. */
    public Reverted revertCommands(CommandSurface surface, CommandTarget target) {
        return revertCommands(surface, target, (node, before) -> false);
    }

    /**
     * Writes the old command, or none, back onto every marked node whose command is now code of the target: Brigadier
     * keeps the existing node when a node of the same name is merged into it and only replaces its command. A node for
     * which {@code stays} is true keeps the target's command and is returned in {@code kept}; nodes that
     * {@code surface} cannot write are returned in {@code failed}.
     */
    public Reverted revertCommands(CommandSurface surface, CommandTarget target, BiPredicate<CommandNode<?>, Object> stays) {
        var labels = new ArrayList<String>();
        var failed = new ArrayList<CommandNode<?>>();
        var kept = new ArrayList<Kept>();
        var seen = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
        BiConsumer<CommandNode<?>, Object> revert = (node, before) -> {
            var now = node.getCommand();
            if (now == null || now == before || !target.classOwned(now) || !seen.add(node)) return;
            if (stays.test(node, before)) kept.add(new Kept(node, before));
            else if (surface.setCommand(node, before)) labels.add(node.getName());
            else failed.add(node);
        };
        extra.forEach((node, before) -> guarded(() -> revert.accept(node, before)));
        tree.changed((node, before) -> {
            if (!extra.containsKey(node) && !left.contains(node)) revert.accept(node, before);
        });
        return new Reverted(labels, failed, kept);
    }

    /** Marked labels whose node is not the marked object any more (replaced or gone). */
    public List<String> differing(CommandSurface surface) {
        var root = surface.root();
        var out = new ArrayList<String>();
        for (var entry : nodes.entrySet()) if (root.getChild(entry.getKey()) != entry.getValue()) out.add(entry.getKey());
        return out;
    }

    /** Labels that are in the tree now and were not marked. */
    public List<String> added(CommandSurface surface) {
        var out = new ArrayList<String>();
        for (var child : surface.root().getChildren()) if (!nodes.containsKey(child.getName())) out.add(child.getName());
        return out;
    }

    /**
     * Puts every marked root node back by identity, never a copy, whatever is at its label now. Does nothing when a
     * data reload replaced the dispatcher since. Returns the labels that were put back.
     */
    public List<String> putBack(CommandSurface surface) {
        if (surface.dispatcher() != dispatcher) return List.of();
        var root = surface.root();
        var back = new ArrayList<String>();
        for (var label : differing(surface)) {
            root.removeCommand(label);
            root.addChild(nodes.get(label));
            back.add(label);
        }
        return back;
    }

    /**
     * Puts marked root nodes back by identity where the load is known to have emptied the label: the load withdrew the
     * node, the target's own fire changed it, or the label held a node of the target that has just been removed
     * ({@code taken}), or it still holds the very node that the target's fire left there. A label that another node
     * holds now is left alone: its owner registered it again. A label that is empty for none of these reasons is
     * returned in {@code unknown}. Does nothing after a data reload.
     */
    public PutBack putBack(CommandSurface surface, Collection<String> taken) {
        if (surface.dispatcher() != dispatcher) return new PutBack(List.of(), List.of());
        var root = surface.root();
        var back = new ArrayList<String>();
        var unknown = new ArrayList<String>();
        for (var entry : nodes.entrySet()) {
            var label = entry.getKey();
            var now = root.getChild(label);
            if (now == entry.getValue() || (now != null && !firedTo(label, now))) continue;
            if (now != null || withdrawn.contains(label) || fired.containsKey(label) || taken.contains(label)) {
                root.removeCommand(label);
                root.addChild(entry.getValue());
                back.add(label);
            } else {
                unknown.add(label);
            }
        }
        return new PutBack(back, unknown);
    }
}
