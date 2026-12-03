package kr.hirest.plugman.velocity.engine;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;

/**
 * A copy of a Throwable as text: class names, messages and stack lines. The original may be of a plugin's own class, and
 * its backtrace refers to plugin classes, so keeping it in a result or a report would keep an unloaded loader alive. Any
 * thread; never throws, whatever the plugin's exception does.
 */
final class PlainCause extends RuntimeException {
    private static final int DEPTH = 8;
    private static final int FRAMES = 40;

    private PlainCause(String message, PlainCause cause) {
        super(message, cause);
    }

    static PlainCause of(Throwable thrown) {
        return of(thrown, 0);
    }

    /**
     * One line: the outermost failure and, when there is another one below, the root cause. Each text appears once: a
     * wrapper made from its cause alone (message = the cause's toString()) says nothing of its own and is left out, and a
     * root line the outer line already ends with is not repeated.
     */
    static String text(Throwable thrown) {
        var outer = thrown;
        for (var i = 0; i < DEPTH && wrapsOnly(outer); i++) outer = below(outer);
        var root = outer;
        for (var i = 0; i < DEPTH && below(root) != null; i++) root = below(root);
        return root == outer || line(outer).endsWith(line(root)) ? line(outer) : line(outer) + " / " + line(root);
    }

    private static boolean wrapsOnly(Throwable thrown) {
        var below = below(thrown);
        if (below == null) return false;
        var own = line(thrown);
        var tail = ": " + line(below);
        // only a class name is left without the cause: a message of its own has a blank in it or before it
        return own.endsWith(tail) && own.indexOf(' ') >= own.length() - tail.length();
    }

    private static PlainCause of(Throwable thrown, int depth) {
        if (thrown instanceof PlainCause plain) return plain;
        var below = below(thrown);
        var copy = new PlainCause(line(thrown), below == null || depth == DEPTH ? null : of(below, depth + 1));
        StackTraceElement[] stack;
        try {
            stack = thrown.getStackTrace();
        } catch (RuntimeException | LinkageError overridden) {
            stack = new StackTraceElement[0];
        }
        copy.setStackTrace(stack.length > FRAMES ? Arrays.copyOf(stack, FRAMES) : stack);
        return copy;
    }

    private static Throwable below(Throwable thrown) {
        try {
            var cause = thrown instanceof InvocationTargetException invoked ? invoked.getTargetException() : thrown.getCause();
            return cause == thrown ? null : cause;
        } catch (RuntimeException | LinkageError overridden) {
            return null;
        }
    }

    private static String line(Throwable thrown) {
        if (thrown instanceof PlainCause) return thrown.getMessage();
        var type = thrown.getClass().getName();
        try {
            var message = thrown.getMessage();
            return message == null ? type : type + ": " + message.strip();
        } catch (RuntimeException | LinkageError overridden) {
            return type + " (its message could not be read)";
        }
    }

    /** No backtrace of our own: it would refer to the classes on the stack. */
    @Override
    public Throwable fillInStackTrace() {
        return this;
    }

    @Override
    public String toString() {
        return getMessage();
    }
}
