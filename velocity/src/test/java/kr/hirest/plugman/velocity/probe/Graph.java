package kr.hirest.plugman.velocity.probe;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Plain classes (defined by the test class loader) that the graph walk tests link into object graphs. */
public final class Graph {
    private Graph() {
    }

    public static class Box {
        public Object value;
        public Object other;

        public Box() {
        }

        public Box(Object value) {
            this.value = value;
        }
    }

    public static class Parent {
        private Object hidden;

        public void hide(Object value) {
            hidden = value;
        }
    }

    public static class Child extends Parent {
        private Object own;

        public void own(Object value) {
            own = value;
        }
    }

    public static class Node {
        public Node next;
        public Object payload;
    }

    public static class Outer {
        public Object held;

        public Object inner() {
            return new Inner();
        }

        public class Inner {
            public Object marker = "inner";

            public Object readOuter() {
                return held;
            }
        }
    }

    public record Rec(Object a, Object b) {
    }

    public enum Mode {
        A, B;
        public Object extra;
    }

    public static final class Flags {
        public static final AtomicBoolean BOMB = new AtomicBoolean();
        public static final AtomicInteger HOSTILE_CALLS = new AtomicInteger();

        private Flags() {
        }
    }

    /** Its static initialiser records that it ran and then fails: the walk must never run it. */
    public static class Bomb {
        public static Object held;

        static {
            Flags.BOMB.set(true);
            if (Flags.BOMB.get()) throw new IllegalStateException("the walk initialised a class");
        }
    }

    public static class Registry {
        public static Object cache;
        public Object own;
    }

    public static class Hidden {
        public static Object cache;
    }

    /** A list that fails and counts every call a walk must not make. */
    public static class HostileList extends ArrayList<Object> {
        @Override
        public java.util.Iterator<Object> iterator() {
            Flags.HOSTILE_CALLS.incrementAndGet();
            throw new AssertionError("iterator of a plugin collection was called");
        }

        @Override
        public int size() {
            Flags.HOSTILE_CALLS.incrementAndGet();
            throw new AssertionError("size of a plugin collection was called");
        }

        @Override
        public String toString() {
            Flags.HOSTILE_CALLS.incrementAndGet();
            throw new AssertionError("toString of a plugin collection was called");
        }
    }

    /** A map class of a plugin: its elements are out of reach, its own fields are not. */
    public static class Cache extends HashMap<String, Object> {
        public Object extra;

        @Override
        public Set<Entry<String, Object>> entrySet() {
            Flags.HOSTILE_CALLS.incrementAndGet();
            throw new AssertionError("entrySet of a plugin map was called");
        }
    }

    public static class StrongWeak extends WeakReference<Object> {
        public Object extra;

        public StrongWeak(Object referent) {
            super(referent);
        }
    }

    public static class Scheduler {
        public Object head;
        public Object tail;
    }
}
