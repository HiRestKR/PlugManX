package kr.hirest.plugman.velocity.probe;

import java.util.Objects;

/**
 * Where the graph walk starts: an object, the label that names it in a path, and how many references deep the walk may
 * follow from it. Created on the walk thread for one walk and dropped with it.
 *
 * @param label    already readable, for example {@code plugin B}
 * @param maxDepth the deepest object that is looked at, counted from {@code start} as 0
 */
public record WalkRoot(String label, Object start, int maxDepth) {
    /** No depth limit: only the object and time limits of the walk apply. */
    public static final int UNLIMITED = Integer.MAX_VALUE;

    public WalkRoot {
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(start, "start");
    }
}
