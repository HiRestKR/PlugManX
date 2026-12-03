package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.BootstrapContext;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventOwner;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.command.BegunCommands;
import kr.hirest.plugman.paper.command.CommandCleaner;
import kr.hirest.plugman.paper.command.CommandEvents;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandMarks;
import kr.hirest.plugman.paper.command.CommandPrecedence;
import kr.hirest.plugman.paper.command.CommandSurface;
import kr.hirest.plugman.paper.command.HelpTopics;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * {@link LoadCommands} on the command package. Handlers of the plugin are timed as plugin code, the search around them
 * is not. When the plugin triggered a data reload while it was loading, the server delivered COMMANDS itself and
 * {@link CommandEvents} skips the fire: that is not a failure. What a load could not write back has no place in its
 * result and is reported at once. Main thread.
 */
final class ServerLoadCommands implements LoadCommands {
    private final CommandSurface surface;
    private final CommandLedger ledger;
    private final CommandEvents.Registrar registrar;
    private final HelpTopics help;
    private final Consumer<Reason> residues;
    private final CommandPrecedence precedence;
    private final CommandCleaner cleaner;
    private final BegunCommands phases;

    ServerLoadCommands(CommandSurface surface, CommandLedger ledger, CommandEvents.Registrar registrar, HelpTopics help, Consumer<Reason> residues) {
        this.surface = Objects.requireNonNull(surface, "surface");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.registrar = Objects.requireNonNull(registrar, "registrar");
        this.help = Objects.requireNonNull(help, "help");
        this.residues = Objects.requireNonNull(residues, "residues");
        precedence = new CommandPrecedence(surface, ledger);
        cleaner = new CommandCleaner(surface, ledger);
        phases = new BegunCommands(surface, ledger, precedence);
    }

    @Override
    public Session begin(PluginId id, StepRecorder rec) {
        return new Running(precedence.begin(id.name()), new CommandEvents(surface, ledger, new Timed(registrar, id, rec)));
    }

    private final class Running implements Session {
        private final CommandEvents events;
        private CommandMarks marks;
        private BegunCommands.Begun begun;
        private final List<String> yielded = new ArrayList<>();

        private Running(CommandMarks marks, CommandEvents events) {
            this.marks = marks;
            this.events = events;
        }

        @Override
        public void pause(TargetRef target) {
            begun = phases.pause(marks, target);
            marks = null;
        }

        @Override
        public void resume(TargetRef target) {
            var resumed = phases.resume(begun, target);
            begun = null;
            marks = resumed.marks();
            yielded.addAll(resumed.yielded());
        }

        @Override
        public void fire(BootstrapContext owner, TargetRef target) {
            fire(owner, BootstrapContext.class, CommandEvents.OwnerKind.BOOTSTRAP, target);
        }

        @Override
        public void fire(Plugin owner, TargetRef target) {
            fire(owner, Plugin.class, CommandEvents.OwnerKind.PLUGIN, target);
        }

        private void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> type, CommandEvents.OwnerKind kind, TargetRef target) {
            events.fire(owner, type, kind, marks, target);
        }

        @Override
        public List<CleanCount> apply(TargetRef target) {
            var outcome = precedence.apply(marks, target);
            help.add(target, cleaner.namedLabels(target), label -> cleaner.heldBefore(target, label));
            marks = null;
            outcome.residues().forEach(residues);
            yielded.addAll(outcome.yielded());
            return CommandPrecedence.Outcome.displaced((int) yielded.stream().distinct().count());
        }

        /** A paused target is resumed first, for marks that are not older than what others did. Also after {@link #apply}, when there are no marks any more: then the labels are given back as by an unload. */
        @Override
        public OperationCommands.Gone abandon(TargetRef target) {
            if (begun != null) resume(target);
            var result = marks == null ? cleaner.unload(target) : cleaner.abandonLoad(target, marks);
            marks = null;
            return ServerCommands.gone(help, target, result);
        }
    }

    private record Timed(CommandEvents.Registrar server, PluginId id, StepRecorder rec) implements CommandEvents.Registrar {
        @Override
        public boolean invalid() {
            return server.invalid();
        }

        @Override
        public void setValid() {
            server.setValid();
        }

        @Override
        public void invalidate() {
            server.invalidate();
        }

        @Override
        public void fire(LifecycleEventOwner owner, Class<? extends LifecycleEventOwner> ownerClass) {
            try (var code = rec.pluginCode(Step.COMMANDS, id)) {
                server.fire(owner, ownerClass);
            }
        }
    }
}
