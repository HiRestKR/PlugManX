package kr.hirest.plugman.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.core.command.CommandProfile;
import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.update.HttpSettings;
import kr.hirest.plugman.core.wire.CoreEnv;
import kr.hirest.plugman.core.wire.CoreServices;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.command.ConsoleCommand;
import kr.hirest.plugman.velocity.engine.ClassPreload;
import kr.hirest.plugman.velocity.engine.EngineFactory;
import kr.hirest.plugman.velocity.hooks.ApiLink;
import kr.hirest.plugman.velocity.hooks.VelocityHooks;
import kr.hirest.plugman.velocity.internals.InternalsGate;
import kr.hirest.plugman.velocity.internals.VelocitySelfCheck;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.ClassIndexCapture;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;
import kr.hirest.plugman.velocity.platform.PlatformParts;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.ProxyPhase;
import kr.hirest.plugman.velocity.platform.VelocityPlatform;
import kr.hirest.plugman.velocity.platform.VelocityTasks;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The Velocity plugin. Its constructor, which the proxy runs before any {@code ProxyInitializeEvent}, checks the proxy's
 * internals once, before any class that links them is loaded. When the check is ok it replaces the plugin registry by
 * thread safe collections (see {@code ConcurrentRegistries}) and makes the engine; otherwise the proxy stays as it is and
 * every operation is refused.
 *
 * <p>On {@code ProxyInitializeEvent}, first of all handlers, core starts (config, messages, command). From
 * {@code ProxyPreShutdownEvent} on nothing is loaded; it waits a few seconds for the step that runs. On
 * {@code ProxyShutdownEvent}, again first, core ends on the engine thread; an engine thread that is inside the code of a
 * plugin is waited for only a few seconds and never interrupted. The data folder is {@code plugins/PlugManX}; plugins that
 * are disabled are remembered in memory only.
 */
public final class PlugManVelocity {
    private static final String DATA_FOLDER = "PlugManX";
    private static final Duration SHUTDOWN_WAIT = Duration.ofSeconds(5);

    private final ProxyServer server;
    private final Logger logger;
    private final Path ownFolder;
    private final Path plugins;
    private final InternalsGate.Opened internals;
    private final long selfCheckMillis;
    private final VelocityTasks tasks;
    private final ClassIndex classIndex = new ClassIndex();
    private final LoadingPlugin loading = new LoadingPlugin();
    private final PlatformParts parts;
    private final VelocityPlatform platform;
    private volatile ApiLink api;
    private volatile CoreServices core;
    private volatile ProxyPhase phase = ProxyPhase.RUNNING;

    @Inject
    public PlugManVelocity(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory) {
        this.server = server;
        this.logger = logger;
        ownFolder = dataDirectory;
        plugins = dataDirectory.getParent();
        var began = Instant.now();
        var started = System.nanoTime();
        var proxy = server.getClass().getClassLoader();
        internals = InternalsGate.open(VelocitySelfCheck.runLive(server, proxy, PlugManVelocity.class.getClassLoader()), server, proxy);
        selfCheckMillis = (System.nanoTime() - started) / 1_000_000;
        tasks = new VelocityTasks(this::failed);
        var infos = new PluginInfos(server.getPluginManager(), server.getCommandManager(), this::ignored, proxyJar(server), began);
        parts = parts(infos);
        platform = new VelocityPlatform(server, internals.selfCheck(), infos, parts, tasks,
            new VelocityHooks(server.getPluginManager(), server.getEventManager(), tasks, this::text, VelocityHooks.LIMIT), plugins,
            dataDirectory.resolveSibling(DATA_FOLDER), () -> phase != ProxyPhase.RUNNING || server.isShuttingDown());
    }

    /** The only place that links the engine, and only when the gate is open. */
    private PlatformParts parts(PluginInfos infos) {
        if (internals.internals().isEmpty()) return PlatformParts.closed(internals.selfCheck().missingRequired(), this::text);
        return EngineFactory.create(server, internals.internals().get(), tasks, plugins, infos, classIndex, () -> phase, loading, this::text, logger::warn,
            this::debug, logger::info);
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onInit(ProxyInitializeEvent event) {
        var folder = plugins.toAbsolutePath().getParent();
        core = CoreServices.start(platform, new CoreEnv(template(), ConfigFlavor.VELOCITY, Optional.of(ownFolder.resolve("config.yml")), folder,
            new CommandProfile(ConsoleCommand.LABEL, Optional.empty(), false), line -> server.getConsoleCommandSource().sendMessage(line), logger::info,
            Clock.systemUTC(), System::nanoTime, ZoneId.systemDefault(), HttpSettings.defaults()));
        api = new ApiLink(core.state(), core.operations()::busy, server.getPluginManager(), loading);
        PlugManBridge.install(api);
        parts.listener().ifPresent(listener -> server.getEventManager().register(this, listener));
        var commands = server.getCommandManager();
        commands.register(commands.metaBuilder(ConsoleCommand.LABEL).plugin(this).build(), new ConsoleCommand(core.router()));
        var values = core.config().values();
        for (var line : StartupLines.of(internals.selfCheck(), VelocitySelfCheck.VERIFIED_BUILD, values.showWarning(), values.debug(), selfCheckMillis)) {
            logger.info(text(line));
        }
        if (internals.internals().isPresent()) {
            tasks.async(() -> ClassIndexCapture.run(server.getPluginManager(), internals, classIndex, this::failed));
            tasks.async(this::loadClasses);
        }
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onCommand(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof ConsoleCommandSource) || !event.getResult().isAllowed()) return;
        ConsoleCommand.redirect(event.getCommand()).ifPresent(line -> event.setResult(CommandExecuteEvent.CommandResult.command(line)));
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onPreShutdown(ProxyPreShutdownEvent event) throws InterruptedException {
        phase = ProxyPhase.PRE_SHUTDOWN;
        tasks.asMain(() -> {
        }, SHUTDOWN_WAIT);
    }

    @Subscribe(order = PostOrder.FIRST)
    public void onShutdown(ProxyShutdownEvent event) throws InterruptedException {
        if (tasks.closed()) return;
        phase = ProxyPhase.SHUTDOWN;
        var ending = core;
        var ended = ending == null || tasks.asMain(ending::close, SHUTDOWN_WAIT);
        PlugManBridge.uninstall(api);
        var drained = tasks.close(ended ? SHUTDOWN_WAIT : Duration.ZERO);
        if (!ended || !drained) logger.warn(text(Reason.of(MessageKey.ENGINE_PROXY_STILL_BUSY)));
    }

    /** The first operation shall not wait for the classes of PlugManX. */
    private void loadClasses() {
        var thread = Thread.currentThread();
        var priority = thread.getPriority();
        thread.setPriority(Thread.MIN_PRIORITY);
        try {
            var result = ClassPreload.ownJar(tasks::closed);
            if (debug()) logger.info("Warm-up: {} classes, {} cannot be used on this proxy", result.loaded(), result.skipped());
        } catch (IOException e) {
            if (debug()) logger.info("Warm-up: {}", e.toString());
        } finally {
            thread.setPriority(priority);
        }
    }

    private Collection<String> ignored() {
        var running = core;
        return running == null ? List.of() : running.config().values().ignoredPlugins().stream().map(PluginId::name).toList();
    }

    private boolean debug() {
        var running = core;
        return running != null && running.config().values().debug();
    }

    private String text(Reason reason) {
        var running = core;
        return running == null ? reason.key().path() + " " + reason.args() : running.messages().plain(reason);
    }

    private void failed(Throwable thrown) {
        logger.error(text(Reason.of(MessageKey.ERROR_INTERNAL, thrown.toString())), thrown);
    }

    private static String template() {
        try (var in = PlugManVelocity.class.getResourceAsStream("/config.yml")) {
            if (in == null) throw new IllegalStateException("config.yml is missing from the PlugManX jar");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The jar the proxy runs from, shown as the jar of its virtual plugin. */
    private static Path proxyJar(ProxyServer server) {
        try {
            return Path.of(server.getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | RuntimeException e) {
            return Path.of("velocity.jar");
        }
    }
}
