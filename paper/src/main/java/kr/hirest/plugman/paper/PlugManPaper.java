package kr.hirest.plugman.paper;

import bukkit.com.rylinaux.plugman.api.PlugManBridge;
import io.papermc.paper.ServerBuildInfo;
import kr.hirest.plugman.paper.check.InternalsGate;
import kr.hirest.plugman.paper.check.InternalsSelfCheck;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.paper.engine.LoadTimes;
import kr.hirest.plugman.paper.engine.StepTrace;
import kr.hirest.plugman.paper.wire.OpenParts;
import net.kyori.adventure.text.Component;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * The Paper plugin. At start (main thread) it checks the server internals once, before any class that links them is
 * loaded; when a required one is missing core says so on the console, every operation is refused, and the server is left
 * alone. Everything that runs is one {@link Runtime}, so being disabled and enabled again leaves nothing of the first.
 */
public final class PlugManPaper extends JavaPlugin {
    private Runtime runtime;
    private Instant loaded;

    /** Before the first tick every jar of the server start is open already. */
    @Override
    public void onLoad() {
        loaded = getServer().getCurrentTick() == 0 ? Instant.now() : jvmStart();
    }

    /** The command is registered first: the server refuses that for an instance that was enabled before, and then nothing has begun. */
    @Override
    public void onEnable() {
        registerCommand(RootCommand.LABEL, "PlugManX", RootCommand.ALIASES, new RootCommand(() -> {
            var running = runtime;
            return running == null ? Optional.empty() : running.router();
        }));
        var build = ServerBuild.of(ServerBuildInfo.buildInfo());
        var opened = InternalsGate.open(InternalsSelfCheck.runLive(getServer().getClass().getClassLoader(), build.text()));
        var started = new Runtime(new Host(opened, build.text()));
        runtime = started;
        started.start();
        started.report(build);
        PlugManBridge.setOn(true);
    }

    @Override
    public void onDisable() {
        PlugManBridge.setOn(false);
        var running = runtime;
        runtime = null;
        if (running != null) running.close();
    }

    private Instant startMoment() {
        return loaded == null ? jvmStart() : loaded;
    }

    private static Instant jvmStart() {
        return Instant.ofEpochMilli(ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    /** Links the engine, so it is only reached through an open gate. */
    private static final class Open {
        static ServerParts parts(InternalsGate.Opened opened, Host host, Runtime runtime, LoadTimes times) {
            return new OpenParts(opened.internals().orElseThrow(), host.tasks, times, runtime::text, host::warn,
                line -> host.debug(runtime, line), host.plugin().getLogger(), new StepTrace(runtime::debugging, System::nanoTime, runtime::trace));
        }
    }

    private final class Host implements Runtime.Host {
        private final InternalsGate.Opened opened;
        private final String build;
        private final PaperTasks tasks = new PaperTasks(PlugManPaper.this);

        private Host(InternalsGate.Opened opened, String build) {
            this.opened = opened;
            this.build = build;
        }

        private PlugManPaper plugin() {
            return PlugManPaper.this;
        }

        @Override
        public PaperTasks tasks() {
            return tasks;
        }

        @Override
        public ServerParts parts(Runtime running) {
            if (opened.internals().isEmpty()) return new ClosedParts(startMoment());
            return Open.parts(opened, this, running, new LoadTimes(Clock.systemUTC(), startMoment()));
        }

        @Override
        public PaperPlatform.Server server() {
            return new BukkitServer(getServer(), getDataFolder().toPath(), build);
        }

        @Override
        public SelfCheck selfCheck() {
            return opened.selfCheck();
        }

        @Override
        public void register(Listener listener) {
            getServer().getPluginManager().registerEvents(listener, PlugManPaper.this);
        }

        @Override
        public void unregisterAll() {
            HandlerList.unregisterAll(PlugManPaper.this);
        }

        @Override
        public String configTemplate() {
            try (var in = PlugManPaper.class.getResourceAsStream("/config.yml")) {
                if (in == null) throw new IllegalStateException("config.yml is missing from the PlugManX jar");
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void console(Component line) {
            getServer().getConsoleSender().sendMessage(line);
        }

        @Override
        public void resultLine(String line) {
            getSLF4JLogger().info(line);
        }

        private void warn(String line) {
            getSLF4JLogger().warn(line);
        }

        private void debug(Runtime running, String line) {
            if (running.debugging()) getSLF4JLogger().info(line);
            else getSLF4JLogger().debug(line);
        }

        @Override
        public void problem(String what, Throwable cause) {
            getSLF4JLogger().error(what, cause);
        }
    }
}
