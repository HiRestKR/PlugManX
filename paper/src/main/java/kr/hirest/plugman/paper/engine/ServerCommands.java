package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.command.CommandCleaner;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandResend;
import kr.hirest.plugman.paper.command.CommandSurface;
import kr.hirest.plugman.paper.command.HelpTopics;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/** {@link OperationCommands} on the command package. Main thread. */
final class ServerCommands implements OperationCommands {
    private static final String HELP = MessageKey.CLEAN_HELP.path().substring("clean.".length());

    private final CommandLedger ledger;
    private final HelpTopics help;
    private final CommandCleaner cleaner;
    private final CommandResend resend;
    private final Supplier<? extends Collection<? extends Player>> players;
    private final Runnable settle;

    /**
     * @param settle the command package's last step before the resend
     */
    ServerCommands(CommandSurface surface, CommandLedger ledger, HelpTopics help, CommandResend resend,
                   Supplier<? extends Collection<? extends Player>> players, Runnable settle) {
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.help = Objects.requireNonNull(help, "help");
        this.resend = Objects.requireNonNull(resend, "resend");
        this.players = Objects.requireNonNull(players, "players");
        this.settle = Objects.requireNonNull(settle, "settle");
        cleaner = new CommandCleaner(surface, ledger);
    }

    @Override
    public void beginOperation() {
        ledger.beginOperation();
    }

    @Override
    public Gone unload(TargetRef target) {
        return gone(help, target, cleaner.unload(target));
    }

    @Override
    public Gone prune(TargetRef target) {
        var result = cleaner.pruneChildren(target);
        var gone = new Gone(result.counts(), List.copyOf(result.residues()), result.prunePending());
        result.close();
        return gone;
    }

    @Override
    public void settle() {
        settle.run();
    }

    @Override
    public Resent resend() {
        var progress = resend.start(players.get());
        return new Resent(progress.planned(), progress.skipped());
    }

    @Override
    public void endOperation() {
        ledger.endOperation();
        help.endOperation();
    }

    /** Takes the help topics along and drops the result, which refers to the removed nodes. */
    static Gone gone(HelpTopics help, TargetRef target, CommandCleaner.Result result) {
        try {
            var counts = new ArrayList<CleanCount>(result.counts());
            var residues = new ArrayList<>(result.residues());
            try {
                var topics = help.remove(target, result);
                if (topics > 0) counts.add(new CleanCount(HELP, topics));
                help.restore(result.restored());
            } catch (RuntimeException | LinkageError e) {
                residues.add(Reason.of(MessageKey.RESIDUE_STEP_FAILED, MessageKey.CLEAN_HELP, PlainCause.text(e)));
            }
            return new Gone(List.copyOf(counts), List.copyOf(residues), result.prunePending());
        } finally {
            result.close();
        }
    }
}
