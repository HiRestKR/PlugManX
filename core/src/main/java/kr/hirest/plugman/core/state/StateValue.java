package kr.hirest.plugman.core.state;

import kr.hirest.plugman.core.platform.Encoded;

import java.util.List;

/**
 * A copy of one handed-over value. Only JDK and server objects are in it: immutable values, enum constants, cloned
 * primitive arrays and the server's own encoded form.
 */
sealed interface StateValue {
    /**
     * An immutable JDK value or an enum constant of the JDK or the server.
     */
    record Plain(Object value) implements StateValue {
    }

    record Primitives(Object array) implements StateValue {
    }

    enum Kind {
        LIST, SET
    }

    record Items(Kind kind, List<StateValue> elements) implements StateValue {
    }

    /**
     * Keys are String, Integer, Long, UUID or enum constants, so they need no copy.
     */
    record Entries(List<Object> keys, List<StateValue> values) implements StateValue {
    }

    record Server(Encoded encoded) implements StateValue {
    }
}
