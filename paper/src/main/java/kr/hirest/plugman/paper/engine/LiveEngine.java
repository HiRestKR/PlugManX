package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import io.papermc.paper.threadedregions.scheduler.FoliaAsyncScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.PaperTasks;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.MissingInternalException;
import kr.hirest.plugman.paper.clean.ClassLoaderGroups;
import kr.hirest.plugman.paper.clean.CleanRehearsal;
import kr.hirest.plugman.paper.clean.DeadlineCapture;
import kr.hirest.plugman.paper.clean.GuiOwnerLedger;
import kr.hirest.plugman.paper.clean.QuietCheck;
import kr.hirest.plugman.paper.clean.RecipeRefresh;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandLook;
import kr.hirest.plugman.paper.command.CommandResend;
import kr.hirest.plugman.paper.command.HelpTopics;
import kr.hirest.plugman.paper.command.ServerHelp;
import kr.hirest.plugman.paper.command.ServerRegistrar;
import kr.hirest.plugman.paper.command.ServerSurface;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.bukkit.Bukkit;
import org.bukkit.permissions.Permission;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Puts the engine together on the running server. Main thread, once, after the self-check passed: linking this class
 * links everything the engine needs. The listeners in {@link Services} are registered by the caller.
 */
public final class LiveEngine {
    /**
     * What the engine shares with the rest of PlugManX.
     *
     * @param guis       a registered listener
     * @param windows    a registered listener
     * @param mark       a registered listener
     * @param ledger     the command ledger, also used by the data reload listener of the command package
     * @param settle     the command package's last step of an operation
     * @param names      the class names of a running plugin's own jar that the cleaners ask the loaders about, no libraries
     * @param dropped    told when a plugin is gone, for the class index
     * @param listener   told about a load, for the class index
     * @param registries absent: registry entries are reported as not applied
     * @param data       absent: {@code --data} fails
     * @param texts      texts of the engine's own problems
     * @param text       turns a reason into the finished line
     * @param problems   a finished line that no result can carry
     * @param trace      the lines of {@code paperReloadDebug}
     * @param debug      a line for the log when PlugManX debugs
     */
    public record Services(GuiOwnerLedger guis, EnableWindowListener windows, EnableMark mark, CommandLedger ledger, Runnable settle,
                           CleanNames names, Consumer<PluginId> dropped, LoadListener listener,
                           Optional<RegistryGate> registries, Optional<DataReloader> data, LoadTimes times, EngineProblem.Texts texts,
                           Function<Reason, String> text, Consumer<String> problems, Logger log, StepTrace trace, Consumer<String> debug) {
    }

    /**
     * @param passes what the engine can look at before the first operation, for {@link WarmUp}
     * @param idle   true while no operation has begun; main thread
     */
    public record Made(PluginEngine engine, List<WarmUp.Pass> passes, BooleanSupplier idle) {
    }

    private LiveEngine() {
    }

    public static Made create(Internals in, PaperTasks tasks, Services s) {
        var handlers = new LifecycleHandlers(in.plugins());
        var deadline = deadlines(in, tasks);
        var storage = (PaperPluginClassLoaderStorage) PaperClassLoaderStorage.instance();
        Supplier<Collection<ConfiguredPluginClassLoader>> global = () -> storage.getGlobalGroup().getClassLoaders();
        var builder = ProviderBuilder.live(in.classLoaders()::loaderOf);
        var finder = LoaderFinder.live(in.classLoaders(), global);
        var surface = new ServerSurface(in);
        var help = new HelpTopics(new ServerHelp(in));
        var look = new CommandLook(surface);
        var groups = groups(in);
        groups.run();
        var load = new LiveLoadServer(in.plugins(), handlers, groups);
        var commands = new ServerCommands(surface, s.ledger, help, new CommandResend(tasks), Bukkit::getOnlinePlayers, s.settle);
        var recipes = RecipeRefresh.live();
        var server = new LiveEngineServer(in.plugins(), in.schedulers(), recipes);
        var steps = new LiveCleanSteps(in, s.guis, s.windows, handlers, commands, load, deadline, global, s.names, s.dropped, s.texts, recipes);
        var loadCommands = new ServerLoadCommands(surface, s.ledger, new ServerRegistrar(in), help, r -> s.problems.accept(s.text.apply(r)));
        var activator = new PluginActivator(load, loadCommands, builder, finder,
            BootstrapFeatures.live(handlers, s.registries), s.mark, windows(s.windows), s.text, s.texts, s.trace);
        var quiet = new QuietCheck(() -> asyncTasks(in), QuietCheck::activeWorkers, QuietCheck::liveThreads);
        var finish = new OperationFinish(server, commands, tasks, s.text, s.texts, s.problems, s.trace);
        // the warm-up is no operation, so it has no lines
        var silent = new OperationFinish(server, commands, tasks, s.text, s.texts, s.problems, StepTrace.OFF);
        var state = new OperationState(commands::beginOperation, quiet::quiet);
        var unloader = new Unloader(server, steps, s.mark, s.text, s.texts, s.trace);
        var engine = new PluginEngine(tasks, new JarPreparer(builder, Prewarm.live(s.log), s.texts), builder, activator,
            unloader, finish, state,
            new PluginEngine.Parts(server, finder, s.times, s.data, s.listener, s.texts, s.text, s.problems, s.trace), ReloadWarm.live(s.debug));
        var looks = List.of(new WarmUp.Pass("baseline", s.windows::markBaseline), new WarmUp.Pass("block flag", handlers::anyBlocksReloading),
            new WarmUp.Pass("resend", () -> new CommandResend(tasks).start(List.of())),
            new WarmUp.Pass("command owners", look::owners), new WarmUp.Pass("command root", look::copyRoot),
            new WarmUp.Pass("permission names", () -> permissions(load)),
            new WarmUp.Pass("cleaners", () -> CleanRehearsal.run(EmptyTarget.make().meta(), in, handlers)),
            new WarmUp.Pass("plugin list", () -> {
                server.find(EmptyTarget.ID);
                server.runningJars();
                load.plugin(EmptyTarget.ID.name());
            }));
        var passes = EnginePasses.of(new EnginePasses.Parts(steps, load, loadCommands, commands, silent, finder,
            with -> new Unloader(server, with, s.mark, s.text, s.texts, StepTrace.OFF), quiet::quiet, looks, s.text));
        return new Made(engine, passes, () -> !state.active());
    }

    private static PluginActivator.Windows windows(EnableWindowListener listener) {
        return new PluginActivator.Windows() {
            @Override
            public void baseline(Collection<Permission> permissions, Collection<?> recipes) {
                listener.markBaseline(permissions, recipes);
            }

            @Override
            public void begun(String plugin, Collection<Permission> permissions, Collection<?> recipes) {
                listener.begun(plugin, permissions, recipes);
            }
        };
    }

    /** What a load asks of the permissions. It adds none: even that would recalculate every player. */
    private static void permissions(LoadServer load) {
        var all = load.permissions();
        var progress = EnginePasses.nothing();
        progress.mark(all, List.of(), load.recipeTable(), load.enabledPlugins());
        for (var permission : all) load.permission(permission.getName());
        progress.newPermissions(load.permissions());
    }

    /**
     * Every main task keeps the scheduler's list it was queued in: tasks of a target in the list that is running now are
     * found only through it (06 A1). Each task has a capture of its own, so a task queued meanwhile does not replace it.
     */
    private static Supplier<DeadlineCapture> deadlines(Internals in, PaperTasks tasks) {
        var scheduler = (FoliaGlobalRegionScheduler) Bukkit.getGlobalRegionScheduler();
        tasks.captureWith(task -> {
            var capture = new DeadlineCapture(in.schedulers(), scheduler);
            return capture.capture(task) ? capture : null;
        });
        return () -> tasks.captured().filter(DeadlineCapture.class::isInstance).map(DeadlineCapture.class::cast)
            .orElseGet(() -> new DeadlineCapture(in.schedulers(), scheduler));
    }

    /** Without the optional member nothing is done; the start line names it then. */
    private static Runnable groups(Internals in) {
        var absent = in.absentOptional().stream().anyMatch(member -> member.endsWith("SimpleListPluginClassLoaderGroup#classloaders"));
        if (absent) return () -> {
        };
        return ClassLoaderGroups.live(in.classLoaders())::makeConcurrent;
    }

    /** Without the optional member only Bukkit workers and threads are looked at. */
    private static Set<? extends ScheduledTask> asyncTasks(Internals in) {
        try {
            return in.schedulers().asyncTasks((FoliaAsyncScheduler) Bukkit.getAsyncScheduler());
        } catch (MissingInternalException optional) {
            return Set.of();
        }
    }
}
