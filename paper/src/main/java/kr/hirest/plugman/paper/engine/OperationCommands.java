package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.Reason;

import java.util.List;

/**
 * The command work of an operation outside of a load: taking a plugin's commands down, and what happens once at the end.
 * Nothing it returns refers to a command node. Main thread.
 */
interface OperationCommands {
    /**
     * @param prunePending a client command tree was being built, so merged children were left for {@link #prune}
     */
    record Gone(List<CleanCount> counts, List<Reason> residues, boolean prunePending) {
        static final Gone NOTHING = new Gone(List.of(), List.of(), false);
    }

    /** The players the one resend was planned for, and those it already had to skip. */
    record Resent(int planned, int skipped) {
    }

    /** Before the first change of an operation: without it a reload would give the labels away. */
    void beginOperation();

    /** Unload steps 7 and 8: commands, labels, help topics. */
    Gone unload(TargetRef target);

    /** Tries the pruning again that an unload had to leave. */
    Gone prune(TargetRef target);

    /** Once at the end, before the resend: labels that sit on placed copies are restored again. */
    void settle();

    /** The single resend of the operation. */
    Resent resend();

    /** After the resend was started: every snapshot is forgotten. */
    void endOperation();
}
