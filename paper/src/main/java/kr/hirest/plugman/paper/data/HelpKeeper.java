package kr.hirest.plugman.paper.data;

/**
 * Keeps the help topics that plugins added in code: a data reload throws them away and makes only the server's own again.
 * Main thread.
 */
public interface HelpKeeper {
    /** Taken directly before the reload; only handed back to {@link #restore}. */
    Object snapshot();

    /** Puts back what the reload lost. May run twice with the same snapshot; the second time adds nothing. */
    void restore(Object snapshot);
}
