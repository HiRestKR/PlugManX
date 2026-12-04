package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Engine;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.PaperTasks;
import kr.hirest.plugman.paper.ServerParts;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.check.MissingInternalException;
import kr.hirest.plugman.paper.clean.GoalCleaner;
import kr.hirest.plugman.paper.clean.GuiOwnerLedger;
import kr.hirest.plugman.paper.command.CommandLedger;
import kr.hirest.plugman.paper.command.CommandPrecedence;
import kr.hirest.plugman.paper.command.CommandResend;
import kr.hirest.plugman.paper.command.ServerHelp;
import kr.hirest.plugman.paper.command.ServerSurface;
import kr.hirest.plugman.paper.data.DataReload;
import kr.hirest.plugman.paper.data.LiveRegistriesView;
import kr.hirest.plugman.paper.engine.ClassPreload;
import kr.hirest.plugman.paper.engine.DataReloader;
import kr.hirest.plugman.paper.engine.EnableMark;
import kr.hirest.plugman.paper.engine.LiveEngine;
import kr.hirest.plugman.paper.engine.LoadTimes;
import kr.hirest.plugman.paper.engine.StepTrace;
import kr.hirest.plugman.paper.engine.WarmUp;
import kr.hirest.plugman.paper.inspect.ApiRange;
import kr.hirest.plugman.paper.inspect.DependencyNames;
import kr.hirest.plugman.paper.inspect.PaperJarInspector;
import kr.hirest.plugman.paper.inspect.LiveRegistries;
import kr.hirest.plugman.paper.leak.HolderText;
import kr.hirest.plugman.paper.leak.PaperLeakProbe;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;
import kr.hirest.plugman.paper.link.ClassIndex;
import kr.hirest.plugman.paper.link.LoadedLinkage;
import kr.hirest.plugman.paper.link.ServerLoadedClasses;
import kr.hirest.plugman.paper.registry.ForcedRegistration;
import kr.hirest.plugman.paper.registry.LoginHold;
import kr.hirest.plugman.paper.registry.RegistryCheck;
import net.minecraft.SharedConstants;
import net.minecraft.server.packs.PackType;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.util.ApiVersion;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * The parts of a server that passed the self-check: puts inspector, linkage, engine, registry, data and leak packages
 * together. Linking this class links the engine. Main thread, once per enable of PlugManX.
 */
public final class OpenParts implements ServerParts {
    /** The first one links what the passes use, the others make it worth compiling. */
    private static final int ROUNDS = 8;

    private final Internals in;
    private final NameIndexes indexes;
    private final PluginLoaders loaders = new PluginLoaders();
    private final WorldFindings worlds = new WorldFindings();
    private final CommandTable commands;
    private final PaperJarInspector inspector;
    private final LoadedLinkage linkage;
    private final PaperLeakProbe leaks;
    private final LiveEngine.Made engine;
    private final PaperTasks tasks;
    private final Consumer<String> debug;
    private final LoadTimes times;
    private final List<Listener> listeners;
    private final EnableWindowListener windows = new EnableWindowListener(EnableWindowListener.live());
    private final Consumer<String> problems;
    private volatile WarmUp warmUp;
    private volatile boolean closed;

    /**
     * @param text     turns a reason into the finished line without colours
     * @param problems a finished line for the console
     * @param debug    a line for the log when PlugManX debugs
     * @param trace    the lines about every part of an operation
     */
    public OpenParts(Internals in, PaperTasks tasks, LoadTimes times, Function<Reason, String> text, Consumer<String> problems,
                     Consumer<String> debug, Logger log, StepTrace trace) {
        this.in = in;
        this.times = times;
        this.problems = problems;
        this.tasks = tasks;
        this.debug = debug;
        var texts = new CatalogueTexts(text);
        var handlers = new LifecycleHandlers(in.plugins());
        var surface = new ServerSurface(in);
        var ledger = new CommandLedger();
        var precedence = new CommandPrecedence(surface, ledger);
        var lock = new ReentrantReadWriteLock();
        var logins = new LoginHold();
        var index = new ClassIndex();
        var guis = new GuiOwnerLedger();
        var mark = new EnableMark();
        indexes = new NameIndexes(index, tasks, GoalCleaner.serverClasses());
        commands = new CommandTable(surface, Bukkit::getCurrentTick);
        inspector = new PaperJarInspector(worlds, registries(LiveRegistriesView.live(lock.readLock())), apiRange(), debug);
        linkage = new LoadedLinkage(loaders, new ServerLoadedClasses(in.classLoaders(), loaders::all), index, tasks);
        HolderText.catalogue(new HolderTexts(text));
        leaks = PaperLeakProbe.create(in);
        var forced = ForcedRegistration.live(in.registries(), logins, lock.writeLock(), texts.data());
        var gate = new RegistriesGate(RegistryCheck.live(handlers, forced), texts.data());
        var dataReload = DataReload.live(in, handlers, new HelpTopicKeeper(new ServerHelp(in)), holder -> false, tasks, texts.data(), problems);
        var data = reloader(dataReload);
        engine = LiveEngine.create(in, tasks, new LiveEngine.Services(guis, windows, mark, ledger, () -> {
            precedence.settle();
            commands.changed();
        }, indexes, indexes::dropped, indexes, Optional.of(gate), Optional.of(data), times, texts.engine(), text, problems, log, trace, debug));
        listeners = List.of(mark, guis, windows, logins, new ReloadListener(() -> {
            dataReload.serverReloaded();
            commands.changed();
            return precedence.afterDataReload().resend();
        }, () -> new CommandResend(tasks).start(Bukkit.getOnlinePlayers())));
    }

    private static ApiRange apiRange() {
        var minimum = ((CraftServer) Bukkit.getServer()).minimumAPI;
        return new ApiRange(minimum.getVersionString(), ApiVersion.CURRENT.getVersionString());
    }

    private static LiveRegistries registries(LiveRegistriesView view) {
        var format = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA).major();
        return new LiveRegistries() {
            @Override
            public boolean has(String registry, String key) {
                return view.has(registry, key);
            }

            @Override
            public int dataPackFormat() {
                return format;
            }
        };
    }

    private static DataReloader reloader(DataReload data) {
        return new DataReloader() {
            @Override
            public CompletableFuture<List<CleanCount>> reload(StepRecorder rec, Collection<Path> reloadedJars) {
                return data.reload(rec, reloadedJars);
            }

            @Override
            public void takenDown(Path jar) {
                data.takenDown(jar);
            }

            @Override
            public boolean resentByServer() {
                return data.resentByServer();
            }
        };
    }

    @Override
    public JarInspector inspector() {
        return inspector;
    }

    @Override
    public Linkage linkage() {
        return linkage;
    }

    @Override
    public Engine engine() {
        return engine.engine();
    }

    @Override
    public LeakProbe leakProbe() {
        return leaks;
    }

    @Override
    public Names names(Plugin plugin) {
        var names = DependencyNames.of(plugin.getPluginMeta());
        return new Names(names.required(), names.optional(), names.loadBefore());
    }

    @Override
    public Map<PluginId, List<String>> commands() {
        return commands.byPlugin();
    }

    @Override
    public Map<String, PluginId> commandOwners() {
        return commands.owners();
    }

    @Override
    public Instant loadedAt(PluginId id) {
        return times.loadedAt(id);
    }

    @Override
    public void refresh(Collection<Plugin> plugins) {
        var seen = new ArrayList<Object>(Bukkit.getCommandMap().getKnownCommands().values());
        for (var list : HandlerList.getHandlerLists()) {
            for (var registered : list.getRegisteredListeners()) seen.add(registered.getListener());
        }
        loaders.refresh(plugins, seen);
        worlds.refresh(plugins, Bukkit.getWorlds());
    }

    @Override
    public List<Listener> listeners() {
        return listeners;
    }

    /** Captures the names of what runs already, and takes the API versions and the first baseline on this thread. */
    @Override
    public void start(Collection<Plugin> plugins) {
        windows.markBaseline();
        var versions = new ArrayList<String>();
        for (var plugin : plugins) {
            var version = plugin.getPluginMeta().getAPIVersion();
            if (version != null) versions.add(version);
            try {
                index(plugin);
            } catch (MissingInternalException optional) {
                problems.accept(plugin.getName() + ": " + optional.getMessage());
            }
        }
        inspector.warmUp(versions);
    }

    private void index(Plugin plugin) {
        var loader = plugin.getClass().getClassLoader();
        var jar = in.classLoaders().jar(loader);
        if (jar == null) return;
        var own = new ArrayList<>(List.of(loader));
        var libraries = new ServerLoadedClasses(in.classLoaders(), List::of).libraries(loader);
        if (libraries != null) own.add(libraries);
        indexes.running(new PluginId(plugin.getName()), jar, own);
    }

    @Override
    public void warmUp(BooleanSupplier idle, Runnable plan) {
        var passes = new ArrayList<>(List.of(new WarmUp.Pass("plan", plan), new WarmUp.Pass("command table", () -> {
            commands.byPlugin();
            commands.owners();
        })));
        passes.addAll(engine.passes());
        var rounds = new ArrayList<WarmUp.Pass>();
        for (var round = 0; round < ROUNDS; round++) rounds.addAll(passes);
        var made = new WarmUp(tasks, this::loadClasses, rounds, () -> idle.getAsBoolean() && engine.idle().getAsBoolean(), debug);
        warmUp = made;
        if (!closed) made.start();
    }

    private void loadClasses(BooleanSupplier stop) {
        try {
            var result = ClassPreload.ownJar(stop);
            debug.accept("Warm-up: " + result.loaded() + " classes, " + result.skipped() + " cannot be used on this server");
        } catch (IOException e) {
            debug.accept("Warm-up: classes: " + e);
        }
    }

    @Override
    public void close() {
        closed = true;
        var running = warmUp;
        if (running != null) running.close();
        engine.engine().stopWarming();
        linkage.close();
        HolderText.catalogue(null);
    }
}
