package kr.hirest.plugman.paper.command;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Every node of the server's tree and its command at one moment, in the order of a walk, so that taking it and going
 * through it again reads memory in sequence. A root whose children are the very same objects as those of an earlier root,
 * as the server's and the API's namespaced twins are, shares their place; any other node that hangs in two places is in it
 * twice, with the same command. A table by node is made only when somebody asks about single nodes. Main thread, or the off-main pre-warm on a tree of its own.
 */
final class TreeSnapshot {
    /** A size hint only; the off-main pre-warm may write it too, and a lost write costs one growth. */
    private static volatile int expected = 4096;

    private CommandNode<?>[] nodes = new CommandNode<?>[expected];
    private Object[] commands = new Object[expected];
    /** Where the next sibling of the node at the same index is. */
    private int[] ends = new int[expected];
    /** Where the children of the node at the same index begin and end. */
    private int[] from = new int[expected];
    private int[] to = new int[expected];
    private int size;
    private Map<CommandNode<?>, Integer> index;

    static TreeSnapshot take(CommandNode<CommandSourceStack> root) {
        var made = new TreeSnapshot();
        var families = new IdentityHashMap<CommandNode<?>, Integer>();
        for (var child : root.getChildren()) made.guarded(child, families);
        // a small tree, as of a rehearsal, says nothing about the next one
        expected = Math.max(expected, made.size + (made.size >> 3) + 64);
        return made;
    }

    /** A root that throws is in the snapshot without its children; a plugin may have made its class. */
    private void guarded(CommandNode<CommandSourceStack> node, Map<CommandNode<?>, Integer> families) {
        var at = size;
        try {
            root(node, families);
        } catch (RuntimeException | LinkageError e) {
            size = at + 1;
            if (size > nodes.length) grow();
            nodes[at] = node;
            commands[at] = commandOf(node, null);
            from[at] = to[at] = ends[at] = size;
        }
    }

    private static Object commandOf(CommandNode<?> node, Object otherwise) {
        try {
            return node.getCommand();
        } catch (RuntimeException | LinkageError e) {
            return otherwise;
        }
    }

    /** @param families the roots with children so far, by their first child */
    private void root(CommandNode<CommandSourceStack> node, Map<CommandNode<?>, Integer> families) {
        var children = node.getChildren();
        if (children.isEmpty()) {
            add(node);
            return;
        }
        var twin = families.putIfAbsent(children.iterator().next(), size);
        if (twin == null || !sameChildren(twin, children)) {
            add(node);
            return;
        }
        var at = enter(node);
        from[at] = from[twin];
        to[at] = to[twin];
        ends[at] = size;
    }

    private boolean sameChildren(int twin, Collection<CommandNode<CommandSourceStack>> children) {
        var at = from[twin];
        for (var child : children) {
            if (at >= to[twin] || nodes[at] != child) return false;
            at = ends[at];
        }
        return at == to[twin];
    }

    private int enter(CommandNode<CommandSourceStack> node) {
        if (size == nodes.length) grow();
        nodes[size] = node;
        commands[size] = node.getCommand();
        return size++;
    }

    private void add(CommandNode<CommandSourceStack> node) {
        var at = enter(node);
        from[at] = size;
        var children = node.getChildren();
        if (!children.isEmpty()) for (var child : children) add(child);
        to[at] = ends[at] = size;
    }

    private void grow() {
        var length = size * 2;
        nodes = Arrays.copyOf(nodes, length);
        commands = Arrays.copyOf(commands, length);
        ends = Arrays.copyOf(ends, length);
        from = Arrays.copyOf(from, length);
        to = Arrays.copyOf(to, length);
    }

    /** For how many nodes there is room. */
    int capacity() {
        return nodes.length;
    }

    boolean contains(CommandNode<?> node) {
        return at(node) >= 0;
    }

    private int at(CommandNode<?> node) {
        if (index == null) {
            index = new IdentityHashMap<>(size);
            for (var i = 0; i < size; i++) index.putIfAbsent(nodes[i], i);
        }
        return index.getOrDefault(node, -1);
    }

    /** Every node whose command is another object now, with the one it had; a node that hangs in two places may come twice. */
    void changed(BiConsumer<CommandNode<?>, Object> each) {
        for (var i = 0; i < size; i++) {
            var node = nodes[i];
            if (commandOf(node, commands[i]) != commands[i]) each.accept(node, commands[i]);
        }
    }

    /** The nodes of the tree that the snapshot does not have. */
    Set<CommandNode<?>> added(CommandNode<CommandSourceStack> root) {
        var found = Collections.<CommandNode<?>>newSetFromMap(new IdentityHashMap<>());
        children(root, 0, size, found);
        return found;
    }

    /** Children that are where the snapshot has them are compared in step; only others are looked up. */
    private void children(CommandNode<CommandSourceStack> parent, int begin, int end, Set<CommandNode<?>> found) {
        var at = begin;
        for (var child : childrenOf(parent)) {
            var here = at;
            while (here < end && nodes[here] != child) here = ends[here];
            if (here < end) {
                children(child, from[here], to[here], found);
                at = ends[here];
            } else {
                elsewhere(child, found);
            }
        }
    }

    private void elsewhere(CommandNode<CommandSourceStack> node, Set<CommandNode<?>> found) {
        var known = at(node);
        if (known >= 0) {
            children(node, from[known], to[known], found);
        } else if (found.add(node)) {
            for (var child : childrenOf(node)) elsewhere(child, found);
        }
    }

    private static Collection<CommandNode<CommandSourceStack>> childrenOf(CommandNode<CommandSourceStack> node) {
        try {
            return node.getChildren();
        } catch (RuntimeException | LinkageError e) {
            return List.of();
        }
    }
}
