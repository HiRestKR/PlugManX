package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.command.CommandProfile;
import kr.hirest.plugman.core.config.ConfigFlavor;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.update.HttpSettings;
import kr.hirest.plugman.core.wire.CoreEnv;
import kr.hirest.plugman.core.wire.CoreServices;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.hooks.ApiLink;
import kr.hirest.plugman.velocity.hooks.VelocityHooks;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.LoadingPlugin;
import kr.hirest.plugman.velocity.platform.PlatformParts;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.VelocityPlatform;
import kr.hirest.plugman.velocity.platform.VelocityTasks;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Core, the platform and the engine over a {@link ProxyWorld}, with the commands of the console. */
abstract class CoreRig {
    static final PluginId TARGET = new PluginId("target");

    @TempDir
    Path root;
    ProxyWorld proxy;
    Path plugins;
    VelocityTasks tasks;
    PluginInfos infos;
    VelocityPlatform platform;
    CoreServices core;
    ApiLink link;
    final List<String> debugLines = new CopyOnWriteArrayList<>();
    final LoadingPlugin loading = new LoadingPlugin();
    final List<String> console = new CopyOnWriteArrayList<>();
    final List<String> results = new CopyOnWriteArrayList<>();
    final List<String> notes = new CopyOnWriteArrayList<>();
    final List<Throwable> failures = new CopyOnWriteArrayList<>();
    final AtomicBoolean stopping = new AtomicBoolean();

    final class Console implements Actor {
        @Override
        public void send(Component line) {
            console.add(PlainTextComponentSerializer.plainText().serialize(line));
        }

        @Override
        public boolean has(String permission) {
            return true;
        }

        @Override
        public boolean isConsole() {
            return true;
        }

        @Override
        public Optional<UUID> player() {
            return Optional.empty();
        }

        @Override
        public String name() {
            return "CONSOLE";
        }
    }

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @BeforeEach
    void begin() throws Exception {
        EngineProbe.reset();
        proxy = ProxyWorld.create();
        plugins = Files.createDirectory(root.resolve("plugins"));
        tasks = new VelocityTasks(failures::add);
    }

    void start(boolean open) throws Exception {
        var check = new SelfCheck(open, open ? List.of() : List.of("a#b: field missing"), List.of(), "4.3.1");
        var index = new ClassIndex();
        infos = new PluginInfos(proxy.plugins, proxy.commands, List::of, plugins.resolve("proxy.jar"), Instant.now().plusSeconds(60));
        var parts = open ? EngineFactory.create(proxy.server, proxy.internals, tasks, plugins, infos, index, () -> kr.hirest.plugman.velocity.platform.ProxyPhase.RUNNING, loading, reason -> core.messages().plain(reason), notes::add,
            () -> core.config().values().debug(), debugLines::add)
            : PlatformParts.closed(check.missingRequired(), reason -> core.messages().plain(reason));
        platform = new VelocityPlatform(proxy.server, check, infos, parts, tasks,
            new VelocityHooks(proxy.plugins, proxy.events, tasks, reason -> core.messages().plain(reason), Duration.ofMillis(700)), plugins, plugins.resolve("PlugManX"), stopping::get);
        var template = new String(getClass().getResourceAsStream("/config.yml").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        core = CoreServices.start(platform, new CoreEnv(template, ConfigFlavor.VELOCITY, Optional.of(plugins.resolve("plugmanvelocity/config.yml")), root,
            new CommandProfile("plugmanvelocity", Optional.empty(), false), line -> console.add(PlainTextComponentSerializer.plainText().serialize(line)),
            results::add, Clock.systemUTC(), System::nanoTime, ZoneOffset.UTC, HttpSettings.defaults()));
        link = new ApiLink(core.state(), core.operations()::busy, proxy.plugins, loading);
        PlugManBridge.install(link);
        core.ready().get(60, TimeUnit.SECONDS);
    }

    @AfterEach
    void end() throws Exception {
        PlugManBridge.uninstall(link);
        kr.hirest.plugman.velocity.probe.HolderText.catalogue(null);
        if (core != null) tasks.asMain(core::close, Duration.ofSeconds(5));
        EngineProbe.reset();
        for (var container : proxy.plugins.getPlugins()) {
            var loader = container.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
            if (loader instanceof AutoCloseable closeable && proxy.internals.plugins().isPluginLoader(loader)) closeable.close();
        }
        tasks.close(Duration.ofSeconds(5));
        proxy.close();
        EngineWorld.deleteJars(plugins);
        assertEquals(List.of(), failures);
    }

    /** Types a command that starts an operation and waits for its result line. */
    String operation(String line) throws Exception {
        var before = results.size();
        type(line);
        EngineWorld.eventually(line + ": " + console, () -> results.size() > before);
        return results.getLast();
    }

    void type(String line) {
        core.router().execute(new Console(), "plugmanvelocity", line.split(" "));
    }

    Object main() {
        return proxy.plugins.getPlugin("target").orElseThrow().getInstance().orElseThrow();
    }
}
