package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.command.CommandRouter;
import kr.hirest.plugman.core.config.Config;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.dump.DumpWriter;
import kr.hirest.plugman.core.leak.LeakCanary;
import kr.hirest.plugman.core.leak.LeakTracker;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.op.OperationEnv;
import kr.hirest.plugman.core.op.Operations;
import kr.hirest.plugman.core.plan.Planner;
import kr.hirest.plugman.core.plan.PluginFiles;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.report.ReportText;
import kr.hirest.plugman.core.report.Reports;
import kr.hirest.plugman.core.state.MemoryStateVault;
import kr.hirest.plugman.core.state.StateCodec;
import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.store.StoreFacts;
import kr.hirest.plugman.core.ui.UiController;
import kr.hirest.plugman.core.update.UpdateCheck;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * All of core, wired for one platform. {@link #start} belongs into the start of the plugin: it reads config.yml and
 * messages.yml on the calling thread, everything else runs on tasks. {@link #close} belongs into its end, on the main
 * thread; it ends a running operation and writes its report before it returns. Getters: any thread.
 */
public final class CoreServices implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(CoreServices.class);

    /**
     * How long the end waits for files that are being written.
     */
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(2);

    private final CoreEnv env;
    private final Messages messages;
    private final Config config;
    private final PluginFiles files;
    private final JarStore store;
    private final Planner planner;
    private final StateVault state;
    private final LeakCanary canaries;
    private final LeakTracker leaks;
    private final Reports reports;
    private final ReportText reportText;
    private final ReportLinks links;
    private final Operations operations;
    private final Launcher launcher;
    private final UpdateCheck updates;
    private final DumpWriter dump;
    private final Optional<UiController> ui;
    private final CommandRouter router;
    private final StartTasks startTasks;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final AtomicBoolean closed = new AtomicBoolean();

    private CoreServices(Platform platform, CoreEnv env) {
        this.env = Objects.requireNonNull(env, "env");
        var data = platform.dataDirectory();
        var tasks = platform.tasks();
        messages = new Messages(data, env.clock(), this::console);
        config = new Config(data, env.configTemplate(), env.flavor(), env.importConfig(), env.clock(), this::console);
        config.start();
        messages.start();
        files = new PluginFiles(platform);
        store = new JarStore(data, messages, () -> config.values().jarStore(), env.clock(), this::console);
        var replaced = new ReplacedJars(new StoreFacts(store), platform);
        planner = new Planner(platform, files, replaced, config);
        state = new MemoryStateVault(new StateCodec(platform.stateTypes()), this::console);
        canaries = new LeakCanary();
        leaks = new LeakTracker(tasks, platform.leakProbe(), canaries, env.clock());
        reports = new Reports(env.serverFolder(), data.resolve("reports"), tasks, messages, env.clock(), env.zone(),
            () -> config.values().reports(), this::console);
        reportText = new ReportText(messages, env.zone(), env.serverFolder());
        links = new ReportLinks(reports, new LeakReports(leaks, reports, tasks, this::console), planner::split, tasks);
        var launchers = new AtomicReference<Launcher>();
        operations = new Operations(new OperationEnv(platform, store, messages, new VaultSession(state), links, links,
            planner.measuring(), links::split, line -> resultLine(line, launchers), this::console, env.clock(), env.nanos()));
        launcher = new Launcher(operations, planner, links, closed::get);
        launchers.set(launcher);
        ready.whenComplete((done, error) -> launcher.open());
        updates = new UpdateCheck(platform, () -> config.values().updateCheck(), env.http());
        dump = new DumpWriter(data.resolve("versions.txt"), tasks);
        var commands = new CommandEnv(platform, env.profile(), config, messages, files, launcher, reports,
            reportText, leaks, updates, dump, env.serverFolder(), env.console(), env.resultLine(), env.clock(), env.nanos(), closed::get);
        ui = platform.screens().flatMap(sink -> env.profile().viewers().map(viewers -> new UiController(commands, sink, viewers)));
        router = new CommandRouter(ui.map(screens -> commands.with(env.profile().opening(screens::open))).orElse(commands));
        startTasks = new StartTasks(platform, store, operations::recoverUpdates, replaced, files, reports, this::console, ready, closed::get, new ReentrantLock());
        startTasks.start();
    }

    public static CoreServices start(Platform platform, CoreEnv env) {
        return new CoreServices(platform, env);
    }

    /**
     * Ends everything. A second call does nothing.
     *
     * <p>Takes about 8 s at the worst, and no time when nothing is being written: 2 s for an update file that is being
     * moved and 2 s for a TRACK that runs elsewhere (both in {@link Operations#shutdown}), 2 s for the report files, 2 s
     * for a copy into the jar store. What the steps do themselves (the rest of a running operation, its report files)
     * comes on top.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        guard("commands", router::stop);
        guard("screens", () -> ui.ifPresent(UiController::close));
        guard("reports", links::closing);
        guard("operations", operations::shutdown);
        guard("launcher", launcher::close);
        guard("report files", () -> reports.flush(CLOSE_WAIT));
        guard("jar store", () -> startTasks.awaitWriting(CLOSE_WAIT));
        guard("store lock", store::close);
        guard("state", state::discard);
        guard("leaks", leaks::close);
        guard("canaries", canaries::close);
        guard("updates", updates::close);
        ready.complete(null);
    }

    private static void guard(String what, Runnable job) {
        try {
            job.run();
        } catch (Throwable t) {
            LOG.error("Cannot end {}", what, t);
        }
    }

    /**
     * The last thing every operation does: whoever waits behind it may go on.
     */
    private void resultLine(String line, AtomicReference<Launcher> launchers) {
        try {
            env.resultLine().accept(line);
        } finally {
            var waiting = launchers.get();
            if (waiting != null) waiting.pump();
        }
    }

    /**
     * Prints a line to the console. Never throws.
     */
    private void console(Reason reason) {
        try {
            env.console().accept(messages.line(reason));
        } catch (Throwable t) {
            LOG.error("Cannot print {} {} to the console", reason.key().path(), reason.args(), t);
        }
    }

    public CommandRouter router() {
        return router;
    }

    /**
     * The screens, where the platform has them and knows its players; clicks and departures go there.
     */
    public Optional<UiController> ui() {
        return ui;
    }

    public Config config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }

    public PluginFiles files() {
        return files;
    }

    public JarStore store() {
        return store;
    }

    public Planner planner() {
        return planner;
    }

    /**
     * For state questions and cancelling. Plan and start through {@link #launcher}, which waits for {@link #ready}.
     */
    public Operations operations() {
        return operations;
    }

    public Launcher launcher() {
        return launcher;
    }

    public StateVault state() {
        return state;
    }

    public LeakTracker leaks() {
        return leaks;
    }

    public Reports reports() {
        return reports;
    }

    public ReportText reportText() {
        return reportText;
    }

    public UpdateCheck updates() {
        return updates;
    }

    /**
     * Prepares texts and reports for the first operation. Once, off the main thread; changes nothing.
     */
    public void rehearse() {
        if (closed.get()) return;
        try {
            Rehearsal.run(messages, reportText);
        } catch (IOException | RuntimeException e) {
            LOG.debug("Cannot prepare the first operation", e);
        }
    }

    /**
     * Completes when the running plugins are recorded in the jar store, or PlugManX ends. {@link #launcher} waits for it.
     */
    public CompletableFuture<Void> ready() {
        return ready;
    }
}
