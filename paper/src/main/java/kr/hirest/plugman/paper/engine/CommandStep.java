package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.clean.CleanRun;
import kr.hirest.plugman.paper.clean.CleanStep;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Design steps 7 and 8 as a step of the cleaner: commands, labels and help topics. It comes before the name of the plugin
 * leaves the name table, because the server's command nodes look their owner up there. A failure is fatal. Main thread.
 */
final class CommandStep implements CleanStep {
    private final Supplier<OperationCommands.Gone> work;
    private boolean prunePending;

    CommandStep(Supplier<OperationCommands.Gone> work) {
        this.work = Objects.requireNonNull(work, "work");
    }

    @Override
    public String name() {
        return "commands";
    }

    @Override
    public boolean fatal() {
        return true;
    }

    @Override
    public void run(CleanRun run) {
        var gone = work.get();
        prunePending = gone.prunePending();
        for (var count : gone.counts()) run.count(MessageKey.byPath("clean." + count.what()).orElseThrow(), count.count());
        for (var residue : gone.residues()) run.residue(residue.key(), residue.args().toArray());
    }

    boolean prunePending() {
        return prunePending;
    }
}
