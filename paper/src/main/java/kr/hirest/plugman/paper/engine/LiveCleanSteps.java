package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.provider.PluginProvider;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.threadedregions.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.clean.BlockReloadFlag;
import kr.hirest.plugman.paper.clean.CallbackCleaner;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.DeadlineCapture;
import kr.hirest.plugman.paper.clean.DependencyTreeCleaner;
import kr.hirest.plugman.paper.clean.GentleUnloads;
import kr.hirest.plugman.paper.clean.GoalCleaner;
import kr.hirest.plugman.paper.clean.GuiOwnerLedger;
import kr.hirest.plugman.paper.clean.HandlerListCleaner;
import kr.hirest.plugman.paper.clean.HiddenEntityReset;
import kr.hirest.plugman.paper.clean.LoaderCloser;
import kr.hirest.plugman.paper.clean.MapCleaner;
import kr.hirest.plugman.paper.clean.MetadataCleaner;
import kr.hirest.plugman.paper.clean.PermissionCleaner;
import kr.hirest.plugman.paper.clean.PluginListCleaner;
import kr.hirest.plugman.paper.clean.ProviderCleaner;
import kr.hirest.plugman.paper.clean.RecipeCleaner;
import kr.hirest.plugman.paper.clean.RecipeRefresh;
import kr.hirest.plugman.paper.clean.ResidualDisable;
import kr.hirest.plugman.paper.clean.StaticRegistryCleaner;
import kr.hirest.plugman.paper.clean.TaskCleaner;
import kr.hirest.plugman.paper.clean.UiCleaner;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftEntity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Design section 2, steps 2 to 17, with the server's own objects, in the order of {@link CleanOrder}. All steps are made
 * before the first one runs, so a step that cannot be made leaves the plugin as it is. Main thread.
 */
final class LiveCleanSteps implements CleanSteps {
    private final Internals in;
    private final GuiOwnerLedger guis;
    private final EnableWindowListener windows;
    private final LifecycleHandlers handlers;
    private final OperationCommands commands;
    private final LoadServer load;
    private final Supplier<DeadlineCapture> deadline;
    private final Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global;
    private final CleanNames names;
    private final Consumer<PluginId> dropped;
    private final EngineProblem.Texts texts;
    private final RecipeRefresh refresh;

    /**
     * @param deadline the capture of the main task that is running now
     * @param global   the loaders of the server's global group
     * @param names    the class names the cleaners ask the loaders about, from the plugin's own jar, no libraries
     * @param dropped  told when nothing of the plugin is left that the class index could be asked for
     */
    LiveCleanSteps(Internals in, GuiOwnerLedger guis, EnableWindowListener windows, LifecycleHandlers handlers, OperationCommands commands,
                   LoadServer load, Supplier<DeadlineCapture> deadline,
                   Supplier<? extends Collection<? extends ConfiguredPluginClassLoader>> global,
                   CleanNames names, Consumer<PluginId> dropped, EngineProblem.Texts texts,
                   RecipeRefresh refresh) {
        this.in = Objects.requireNonNull(in, "in");
        this.guis = Objects.requireNonNull(guis, "guis");
        this.windows = Objects.requireNonNull(windows, "windows");
        this.handlers = Objects.requireNonNull(handlers, "handlers");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.load = Objects.requireNonNull(load, "load");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
        this.global = Objects.requireNonNull(global, "global");
        this.names = Objects.requireNonNull(names, "names");
        this.dropped = Objects.requireNonNull(dropped, "dropped");
        this.texts = Objects.requireNonNull(texts, "texts");
        this.refresh = Objects.requireNonNull(refresh, "refresh");
    }

    @Override
    public Work begin(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
        return new Running(id, target, mode, failed);
    }

    private final class Running implements Work {
        private final PluginId id;
        private final TargetRef target;
        private final Mode mode;
        private final LoadProgress failed;
        private final Registrations registrations;
        private final HandlerListCleaner lists;
        private final HiddenEntityReset hidden = HiddenEntityReset.live(in.entities());
        private final LoaderCloser loaders = LoaderCloser.live(in.classLoaders());
        private final Supplier<Collection<String>> goalNames;
        private final TaskCleaner tasks = new TaskCleaner(in.schedulers(), (FoliaGlobalRegionScheduler) Bukkit.getGlobalRegionScheduler(),
            deadline.get(), LiveCleanSteps::entitySchedulers);
        private final CommandStep commandStep;
        private final PermissionCleaner permissions;
        private final List<CleanStep> before;
        private final List<CleanStep> after;

        private Running(PluginId id, TargetRef target, Mode mode, LoadProgress failed) {
            this.id = id;
            this.target = target;
            this.mode = mode;
            this.failed = failed;
            registrations = new Registrations(mode, windows, failed, load);
            Supplier<Collection<String>> eventNames = () -> mode.failedLoad() ? failed.contents().classNames() : names.events(id);
            goalNames = () -> mode.failedLoad() ? failed.contents().classNames() : names.goals(id);
            lists = new HandlerListCleaner(in.misc(), in.classLoaders(), eventNames);
            commandStep = new CommandStep(() -> mode.failedLoad() && failed.commands() != null ? failed.commands().abandon(target) : commands.unload(target));
            permissions = new PermissionCleaner(in.plugins().permissionManager(), Bukkit.getPluginManager(), in.entities(),
                () -> PermissionCleaner.liveSubjects(in.entities()), registrations::permissions, windows::permissionsOfOthers);
            before = CleanOrder.sort(CleanOrder.BEFORE, List.of(UiCleaner.live(guis, in.entities()), lists.collect(), permissions.collect()));
            after = CleanOrder.sort(CleanOrder.after(mode), makeAfter());
        }

        @Override
        public List<CleanStep> before() {
            return before;
        }

        @Override
        public List<CleanStep> after() {
            return after;
        }

        private List<CleanStep> makeAfter() {
            var steps = new ArrayList<CleanStep>();
            steps.add(new ResidualDisable(ResidualDisable.Server.live(), in.misc(), handlers));
            steps.add(hidden.capture());
            steps.add(tasks);
            steps.add(commandStep);
            steps.add(permissions);
            steps.add(new RecipeCleaner(refresh, registrations::recipes, windows::recipesOfOthers));
            steps.add(new MetadataCleaner(MetadataCleaner::liveStores));
            steps.add(new CallbackCleaner(in.misc(), CallbackCleaner::livePackMaps));
            steps.add(new MapCleaner(MapCleaner::liveViews));
            steps.add(GoalCleaner.live(in.entities(), in.classLoaders(), goalNames));
            steps.add(lists.remove());
            steps.addAll(StaticRegistryCleaner.steps(in.misc()));
            steps.add(new GentleUnloads());
            steps.add(ProviderCleaner.live());
            if (!mode.keepsEntry()) steps.add(new PluginListCleaner(in.plugins()));
            steps.add(new DependencyTreeCleaner(in.plugins()));
            steps.add(new BlockReloadFlag(handlers));
            steps.add(new LedgerStep(windows, registrations::mixed,
                texts.apply(EngineProblem.OTHERS_ENABLED, List.of()), () -> dropped.accept(id)));
            steps.add(loaders);
            return steps;
        }

        @Override
        public List<WeakReference<ClassLoader>> closed() {
            return loaders.closed();
        }

        @Override
        public List<CleanStep> finish() {
            return List.of(hidden.reset(), permissions.settle());
        }

        @Override
        public boolean prunePending() {
            return commandStep.prunePending();
        }

        @Override
        public boolean prune() {
            return commands.prune(target).prunePending();
        }

        @Override
        public int sweep() {
            return tasks.sweepGlobal(target);
        }
    }

    @Override
    public List<Reason> left(TargetRef target, Mode mode) {
        var out = new ArrayList<Reason>();
        var meta = target.meta();
        var listed = 0;
        for (var plugin : in.plugins().plugins()) if (target.owns(plugin)) listed++;
        for (var plugin : in.plugins().lookupNames().values()) if (target.owns(plugin)) listed++;
        if (!mode.keepsEntry() && listed > 0) out.add(Reason.of(MessageKey.RESIDUE_REMAINING, "플러그인", String.valueOf(listed), "플러그인 목록"));
        var providers = providers(LaunchEntryPointHandler.INSTANCE.get(Entrypoint.PLUGIN).getRegisteredProviders(), target)
            + providers(LaunchEntryPointHandler.INSTANCE.get(Entrypoint.BOOTSTRAPPER).getRegisteredProviders(), target);
        if (providers > 0) out.add(Reason.of(MessageKey.RESIDUE_REMAINING, "제공자", String.valueOf(providers), "제공자 저장소"));
        for (var loader : global.get()) {
            if (loader.getConfiguration() == meta || target.loaders().contains((ClassLoader) loader)) out.add(Reason.of(MessageKey.RESIDUE_CLASS_LOADER_LIST, meta.getName()));
        }
        return out;
    }

    private static int providers(Iterable<? extends PluginProvider<?>> storage, TargetRef target) {
        var found = 0;
        for (var provider : storage) if (provider.getMeta() == target.meta()) found++;
        return found;
    }

    /** The server's tick list plus the players, whose scheduler may not be in it right now. */
    private static List<EntityScheduler> entitySchedulers() {
        var out = new ArrayList<>(TaskCleaner.tickList());
        for (var player : Bukkit.getOnlinePlayers()) if (player instanceof CraftEntity entity) out.add(entity.taskScheduler);
        return out;
    }
}
