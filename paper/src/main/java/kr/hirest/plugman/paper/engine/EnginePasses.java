package kr.hirest.plugman.paper.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.Cleaner;
import kr.hirest.plugman.paper.command.CommandRehearsal;
import kr.hirest.plugman.paper.command.HelpRehearsal;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import org.bukkit.plugin.Plugin;

/**
 * What the engine does to a plugin, done to {@link EmptyTarget}, for {@link WarmUp}. A failed load takes back what
 * appeared since its marks: its marks are taken in the very pass that looks at them, so nothing has appeared. The block
 * flag of data reloads is only read, because setting it right is a change of its own. Everything of the commands runs in
 * an operation of the ledger that ends in the same pass; the event is delivered to the handlers of nobody, and the
 * players are sent nothing. Main thread, while no
 * operation runs.
 */
final class EnginePasses {
    /** Steps that do something whatever the target is. */
    static final Set<String> NOT_RUN = Set.of("block-reload-flag");
    private static final String COMMANDS = "commands";

    /**
     * @param quiet the question whether code of the target still runs
     * @param looks further questions that take no target
     */
    record Parts(CleanSteps steps, LoadServer load, LoadCommands loadCommands, OperationCommands commands, OperationFinish finish,
                 LoaderFinder finder, Function<CleanSteps, Unloader> unloader, Consumer<TargetRef> quiet, List<WarmUp.Pass> looks, Function<Reason, String> text) {
    }

    private final Parts parts;

    private EnginePasses(Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    static List<WarmUp.Pass> of(Parts parts) {
        return new EnginePasses(parts).all();
    }

    private List<WarmUp.Pass> all() {
        var out = new ArrayList<>(parts.looks());
        out.add(new WarmUp.Pass("finder", () -> parts.finder().find(EmptyTarget.make().meta(), null, null)));
        out.add(new WarmUp.Pass("quiet", () -> parts.quiet().accept(EmptyTarget.make())));
        for (var mode : List.of(CleanSteps.Mode.UNLOAD, CleanSteps.Mode.FAILED_LOAD)) {
            for (var order : List.of(CleanOrder.BEFORE, CleanOrder.after(mode))) {
                for (var step : order) if (!NOT_RUN.contains(step)) out.add(new WarmUp.Pass(mode + " " + step, () -> clean(mode, step)));
            }
            out.add(new WarmUp.Pass(mode + " verify", () -> parts.steps().left(EmptyTarget.make(), mode)));
        }
        out.add(new WarmUp.Pass("load commands", this::loadCommands));
        out.add(new WarmUp.Pass("commands of nobody", () -> CommandRehearsal.run(EmptyTarget.make().meta())));
        out.add(new WarmUp.Pass("help", () -> HelpRehearsal.run(EmptyTarget.make().meta())));
        out.add(new WarmUp.Pass("unload and finish", this::takeDown));
        return out;
    }

    private void clean(CleanSteps.Mode mode, String name) {
        var target = EmptyTarget.make();
        var progress = mode == CleanSteps.Mode.FAILED_LOAD ? progress() : null;
        if (!name.equals(COMMANDS)) {
            run(step(parts.steps().begin(EmptyTarget.ID, target, mode, progress), name), target);
            return;
        }
        inOperation(() -> {
            if (progress != null) progress.commands(parts.loadCommands().begin(EmptyTarget.ID, NoTimes.INSTANCE));
            run(step(parts.steps().begin(EmptyTarget.ID, target, mode, progress), name), target);
        });
    }

    private void run(CleanStep step, TargetRef target) {
        var report = new Cleaner(List.of(step), parts.text()).run(target);
        for (var failure : report.failures()) throw new IllegalStateException(failure.message());
    }

    private static CleanStep step(CleanSteps.Work work, String name) {
        for (var list : List.of(work.before(), work.after())) {
            for (var step : list) if (step.name().equals(name)) return step;
        }
        throw new IllegalStateException("no step " + name);
    }

    private void loadCommands() {
        inOperation(() -> {
            var session = parts.loadCommands().begin(EmptyTarget.ID, NoTimes.INSTANCE);
            session.pause(EmptyTarget.make());
            session.resume(EmptyTarget.make());
            session.fire((Plugin) null, EmptyTarget.make());
            session.apply(EmptyTarget.make());
            parts.commands().prune(EmptyTarget.make());
            parts.commands().settle();
        });
    }

    /** Without a step: they have passes of their own. The state is not the engine's, and has not begun. */
    private void takeDown() {
        var state = new OperationState(() -> {
        }, snapshot -> true);
        parts.unloader().apply(NoSteps.INSTANCE).take(EmptyTarget.ID, EmptyTarget.make(), CleanSteps.Mode.UNLOAD, null, NoTimes.INSTANCE, state);
        parts.finish().run(state);
    }

    private void inOperation(Runnable work) {
        parts.commands().beginOperation();
        try {
            work.run();
        } finally {
            parts.commands().endOperation();
        }
    }

    /** A load that has marked everything there is and done nothing since. */
    private LoadProgress progress() {
        var load = parts.load();
        var made = nothing();
        made.mark(load.permissions(), load.recipes(), load.recipeTable(), load.enabledPlugins());
        return made;
    }

    /** A load that has done nothing. */
    static LoadProgress nothing() {
        return new LoadProgress(new JarDescriptor(EmptyTarget.ID, "0", PluginKind.PAPER, Set.of(), Set.of(), Set.of(), Set.of(), EmptyTarget.ID.name(), 0),
            new PaperPreparedJar.Contents(null, null, null, EmptyTarget.make().meta(), null, List.of()));
    }

    /** A target without a step. */
    private enum NoSteps implements CleanSteps, CleanSteps.Work {
        INSTANCE;

        @Override
        public Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
            return this;
        }

        @Override
        public List<Reason> left(TargetRef target, Mode mode) {
            return List.of();
        }

        @Override
        public List<CleanStep> before() {
            return List.of();
        }

        @Override
        public List<CleanStep> after() {
            return List.of();
        }

        @Override
        public List<WeakReference<ClassLoader>> closed() {
            return List.of();
        }

        @Override
        public List<CleanStep> finish() {
            return List.of();
        }

        @Override
        public boolean prunePending() {
            return false;
        }

        @Override
        public boolean prune() {
            return false;
        }

        @Override
        public int sweep() {
            return 0;
        }
    }

    /** Takes no times: a warm-up is no operation. */
    private enum NoTimes implements StepRecorder {
        INSTANCE;

        private static final Scope SCOPE = () -> {
        };

        @Override
        public Scope enter(Step s, PluginId id) {
            return SCOPE;
        }

        @Override
        public Scope pluginCode(Step s, PluginId id) {
            return SCOPE;
        }

        @Override
        public Scope waiting(Step s, PluginId id) {
            return SCOPE;
        }

        @Override
        public void async(Step s, PluginId id, long nanos) {
        }

        @Override
        public void clean(String what, int n) {
        }
    }
}
