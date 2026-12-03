package kr.hirest.plugman.paper.clean;

/**
 * Collects what plugin code throws inside single items of a step, so that the item after it still runs. A step guards
 * each item with {@link #attempt}, counts what really happened as it goes, and calls {@link #rethrow} at the end so the
 * {@link Cleaner} records the first failure. {@code VirtualMachineError} and {@code ThreadDeath} are never swallowed.
 */
@SuppressWarnings("removal")
final class Failures {
    /** One item of a step. */
    interface Item {
        void run() throws Throwable;
    }

    private Throwable first;

    /**
     * Runs the item.
     *
     * @return true when it did not throw
     */
    boolean attempt(Item item) {
        try {
            item.run();
            return true;
        } catch (Throwable thrown) {
            record(thrown);
            return false;
        }
    }

    /** Keeps the first throwable and adds the others to it as suppressed. */
    void record(Throwable thrown) {
        if (thrown instanceof VirtualMachineError || thrown instanceof ThreadDeath) throw (Error) thrown;
        if (thrown instanceof InterruptedException) Thread.currentThread().interrupt();
        if (first == null) first = thrown;
        else if (first != thrown) first.addSuppressed(thrown);
    }

    boolean any() {
        return first != null;
    }

    /** Throws the first recorded throwable, if any: unchecked ones as they are, a checked one wrapped. */
    void rethrow() {
        if (first == null) return;
        if (first instanceof RuntimeException runtime) throw runtime;
        if (first instanceof Error error) throw error;
        throw new IllegalStateException(first);
    }
}
