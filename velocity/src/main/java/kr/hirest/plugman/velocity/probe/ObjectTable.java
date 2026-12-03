package kr.hirest.plugman.velocity.probe;

import java.util.Arrays;

/**
 * The objects a walk has seen, in the order it saw them, with how it got to each: the object that led to it, the label
 * of that reference, its depth and its root. Membership is by identity. Plain arrays, so that two million objects take
 * about forty megabytes. Strong references: it lives only inside one walk and is emptied by {@link #release()}.
 */
final class ObjectTable {
    private Object[] objects = new Object[1024];
    private int[] parent = new int[1024];
    private int[] edge = new int[1024];
    private int[] depth = new int[1024];
    private short[] root = new short[1024];
    private int[] slots = new int[4096];
    private int size;

    int size() {
        return size;
    }

    Object object(int index) {
        return objects[index];
    }

    int parent(int index) {
        return parent[index];
    }

    int edge(int index) {
        return edge[index];
    }

    int depth(int index) {
        return depth[index];
    }

    int root(int index) {
        return root[index];
    }

    /**
     * Adds the object unless it is already there.
     *
     * @return its index, or the complement ({@code ~index}) of the index it already has
     * @throws OutOfMemoryError when the table cannot grow; it is unchanged then
     */
    int add(Object object, int parentIndex, int edgeLabel, int objectDepth, int rootIndex) {
        var mask = slots.length - 1;
        var at = mix(System.identityHashCode(object)) & mask;
        while (slots[at] != 0) {
            if (objects[slots[at] - 1] == object) return ~(slots[at] - 1);
            at = (at + 1) & mask;
        }
        if (size == objects.length) grow();
        if ((size + 1) * 2 > slots.length) {
            rehash();
            mask = slots.length - 1;
            at = mix(System.identityHashCode(object)) & mask;
            while (slots[at] != 0) at = (at + 1) & mask;
        }
        var index = size++;
        objects[index] = object;
        parent[index] = parentIndex;
        edge[index] = edgeLabel;
        depth[index] = objectDepth;
        root[index] = (short) rootIndex;
        slots[at] = index + 1;
        return index;
    }

    /** Gives an object another way in: it is reached from a root that may look deeper. */
    void rewire(int index, int parentIndex, int edgeLabel, int objectDepth, int rootIndex) {
        parent[index] = parentIndex;
        edge[index] = edgeLabel;
        depth[index] = objectDepth;
        root[index] = (short) rootIndex;
    }

    /** Forgets everything, so that nothing the walk saw stays reachable from here. */
    void release() {
        objects = new Object[0];
        parent = new int[0];
        edge = new int[0];
        depth = new int[0];
        root = new short[0];
        slots = new int[1];
        size = 0;
    }

    private void grow() {
        var length = objects.length * 2;
        var newObjects = Arrays.copyOf(objects, length);
        var newParent = Arrays.copyOf(parent, length);
        var newEdge = Arrays.copyOf(edge, length);
        var newDepth = Arrays.copyOf(depth, length);
        var newRoot = Arrays.copyOf(root, length);
        objects = newObjects;
        parent = newParent;
        edge = newEdge;
        depth = newDepth;
        root = newRoot;
    }

    private void rehash() {
        var bigger = new int[slots.length * 2];
        var mask = bigger.length - 1;
        for (var index = 0; index < size; index++) {
            var at = mix(System.identityHashCode(objects[index])) & mask;
            while (bigger[at] != 0) at = (at + 1) & mask;
            bigger[at] = index + 1;
        }
        slots = bigger;
    }

    private static int mix(int hash) {
        var h = hash * 0x9E3779B9;
        return h ^ (h >>> 16);
    }
}
