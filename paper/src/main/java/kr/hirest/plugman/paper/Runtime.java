package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import kr.hirest.plugman.core.command.CommandProfile;
import kr.hirest.plugman.core.command.CommandRouter;
import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.update.HttpSettings;
import kr.hirest.plugman.core.wire.CoreEnv;
import kr.hirest.plugman.core.wire.CoreServices;
import kr.hirest.plugman.paper.api.ApiLink;
import kr.hirest.plugman.paper.api.DisableCleanup;
import kr.hirest.plugman.paper.ui.ScreenListener;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.time.InstantSource;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/**
 * One enabled PlugManX, from its start to its end: core, the parts, the listeners. {@link #start} either starts all of it
 * or leaves nothing behind; {@link #close} may be called at any point and twice. What other plugins or tools do to the
 * plugin object does not matter, because nothing is kept outside of this object. Main thread.
 */
final class Runtime {
    /** What it needs from the plugin and the server. */
    interface Host {
        PaperTasks tasks();

        /** The parts for this self-check; the function gives the text of a reason. */
        ServerParts parts(Runtime runtime);

        PaperPlatform.Server server();

        SelfCheck selfCheck();

        /** Registers listeners, and takes all of PlugManX's listeners away again. */
        void register(Listener listener);

        void unregisterAll();

        String configTemplate();

        void console(Component line);

        void resultLine(String line);

        void problem(String what, Throwable cause);
    }

    private static final Set<PluginId> OWN = Set.of(new PluginId("PlugManX"), new PluginId("PlugMan"));

    private final Host host;
    private ServerParts parts;
    private volatile CoreServices core;
    private ApiLink link;

    Runtime(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    /** On a failure everything that was started is ended before the exception leaves. */
    void start() {
        try {
            parts = host.parts(this);
            var server = host.server();
            var infos = new PaperPluginInfos(parts, this::ignored, OWN, server.pluginsDirectory());
            var platform = new PaperPlatform(server, parts, host.selfCheck(), host.tasks(), infos, PaperHooks.running(server::plugins));
            core = CoreServices.start(platform, new CoreEnv(host.configTemplate(), ConfigFlavor.SERVER, Optional.empty(),
                server.pluginsDirectory().toAbsolutePath().normalize().getParent(), CommandProfile.withScreens(RootCommand.LABEL, true,
                id -> server.player(id).map(SenderActor::new)),
                host::console, host::resultLine, InstantSource.system(), System::nanoTime, ZoneId.systemDefault(), HttpSettings.defaults()));
            for (var listener : parts.listeners()) host.register(listener);
            link = new ApiLink(core.state(), core.operations()::busy, Bukkit::isPrimaryThread);
            PlugManBridge.retainOnly(server.plugins());
            PlugManBridge.install(link);
            host.register(new DisableCleanup());
            core.ui().ifPresent(screens -> host.register(new ScreenListener(screens::click, screens::quit)));
            parts.start(server.plugins());
            var started = core;
            var warm = parts;
            started.ready().thenRun(() -> {
                warm.warmUp(() -> !started.operations().busy(), platform::pluginsForPlan);
                rehearse(started);
            });
        } catch (RuntimeException | Error e) {
            close();
            throw e;
        }
    }

    /** Says on the console when this build is not a verified one, as far as the config asks for it. */
    void report(ServerBuild build) {
        var running = core;
        if (running == null) return;
        for (var line : StartupLines.of(host.selfCheck(), build, running.config().values().showWarning())) host.console(running.messages().line(line));
    }

    /** The router, while core runs. Any thread. */
    Optional<CommandRouter> router() {
        var running = core;
        return running == null ? Optional.empty() : Optional.of(running.router());
    }

    /** The text of a reason without colours; before core is there, its key. Any thread. */
    String text(Reason reason) {
        var running = core;
        return running == null ? reason.key().path() + reason.args() : running.messages().plain(reason);
    }

    /** Whether the config asks for the lines about every part of an operation. Any thread. */
    boolean debugging() {
        var running = core;
        return running != null && running.config().values().debug();
    }

    /** One of these lines. Any thread. */
    void trace(Reason line) {
        var running = core;
        if (running != null) host.console(running.messages().line(line));
    }

    /** A disabled plugin gets no task any more, and needs none. */
    private void rehearse(CoreServices started) {
        try {
            host.tasks().async(started::rehearse);
        } catch (RuntimeException closing) {
            // nothing follows that it could help
        }
    }

    /** Operations that still run are brought to an end here and now, counted as main. */
    void close() {
        var running = core;
        if (running != null) guard("core", () -> host.tasks().asMain(running::close));
        core = null;
        if (link != null) PlugManBridge.uninstall(link);
        link = null;
        if (parts != null) guard("parts", parts::close);
        parts = null;
        guard("listeners", host::unregisterAll);
        guard("tasks", () -> host.tasks().close());
    }

    private Set<PluginId> ignored() {
        var running = core;
        return running == null ? Set.of() : running.config().values().ignoredPlugins();
    }

    private void guard(String what, Runnable job) {
        try {
            job.run();
        } catch (RuntimeException | LinkageError e) {
            host.problem("cannot end " + what, e);
        }
    }
}
