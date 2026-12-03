package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.util.ProxyVersion;
import kr.hirest.plugman.velocity.PlugManVelocity;
import kr.hirest.plugman.velocity.testkit.FakePlayers;
import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import java.io.Closeable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plugin class itself with an open gate: loaded by a real plugin class loader, over the real managers of the proxy,
 * driven by the events the proxy sends.
 */
class PlugManOnProxyTest {
    @TempDir
    Path root;
    private final List<String> console = new CopyOnWriteArrayList<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private ProxyWorld world;
    private Path plugins;
    private URLClassLoader loader;
    private ConsoleCommandSource source;
    private Object plugman;

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @BeforeEach
    void construct() throws Exception {
        EngineProbe.reset();
        world = ProxyWorld.create();
        plugins = Files.createDirectory(root.resolve("plugins"));
        source = (ConsoleCommandSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ConsoleCommandSource.class}, (proxy, method, args) -> switch (method.getName()) {
            case "sendMessage" -> {
                if (args[0] instanceof Component line) console.add(PlainTextComponentSerializer.plainText().serialize(line));
                yield null;
            }
            case "hasPermission" -> true;
            case "getPermissionValue" -> Tristate.TRUE;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "console";
            default -> null;
        });
        world.realConsole = source;
        var server = (ProxyServer) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {ProxyServer.class}, (proxy, method, args) ->
            method.getName().equals("getVersion") ? new ProxyVersion("Velocity", "test", "4.3.1") : Proxy.getInvocationHandler(world.server).invoke(world.server, method, args));
        var logger = (Logger) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Logger.class}, (proxy, method, args) -> {
            if (args != null && args[0] instanceof String line) log.add(method.getName() + " " + line);
            return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
        });
        URL main = PlugManVelocity.class.getProtectionDomain().getCodeSource().getLocation();
        try (var tools = new URLClassLoader(new URL[] {EnginePlugins.classes().toUri().toURL()}, getClass().getClassLoader())) {
            var type = tools.loadClass("ep.ChildFirst");
            loader = (URLClassLoader) type.getConstructor(URL[].class).newInstance((Object) new URL[] {main});
            type.getMethod("addToClassloaders").invoke(loader);
        }
        plugman = loader.loadClass("kr.hirest.plugman.velocity.PlugManVelocity").getConstructor(ProxyServer.class, Logger.class, Path.class)
            .newInstance(server, logger, plugins.resolve("plugmanvelocity"));
        assertFalse(plugman instanceof PlugManVelocity, "it is the class of the plugin class loader");
        var container = world.internals.plugins().newContainer(new Fakes.Description("plugmanvelocity"));
        world.internals.plugins().setInstance(container, plugman);
        world.internals.plugins().registerPlugin(world.plugins, container);
    }

    @AfterEach
    void end() throws Exception {
        EngineProbe.reset();
        event("onShutdown", new ProxyShutdownEvent());
        for (var container : world.plugins.getPlugins()) {
            var own = container.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
            if (own instanceof Closeable closeable && world.internals.plugins().isPluginLoader(own)) closeable.close();
            var pool = world.internals.plugins().service(container);
            if (pool != null) pool.shutdownNow();
        }
        loader.close();
        world.close();
        EngineWorld.deleteJars(plugins);
    }

    private void event(String handler, Object event) throws Exception {
        try {
            plugman.getClass().getMethod(handler, event.getClass()).invoke(plugman, event);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    private void type(String line) throws Exception {
        assertTrue(world.commands.executeImmediatelyAsync(source, line).get(60, TimeUnit.SECONDS), line);
    }

    private String operation(String line) throws Exception {
        var before = results().size();
        type(line);
        EngineWorld.eventually(line + ": " + console + log, () -> results().size() > before);
        return results().getLast();
    }

    private List<String> results() {
        return log.stream().filter(line -> line.startsWith("info PLUGMAN-RESULT")).toList();
    }

    private String redirected(CommandSource from, String line, boolean denied) throws Exception {
        var event = new CommandExecuteEvent(from, line);
        if (denied) event.setResult(CommandExecuteEvent.CommandResult.denied());
        event("onCommand", event);
        return event.getResult().isAllowed() ? event.getResult().getCommand().orElse(line) : "denied";
    }

    @Test
    void fromTheStartToTheEnd() throws Exception {
        event("onInit", new ProxyInitializeEvent());
        EngineWorld.eventually("ready: " + console, () -> console.toString().contains("4.3.1"));
        assertTrue(Files.exists(plugins.resolve("PlugManX/config.yml")));
        assertNotNull(world.commands.getCommandMeta("plugmanvelocity"));
        assertEquals(plugman, world.commands.getCommandMeta("plugmanvelocity").getPlugin());

        EnginePlugins.jar(plugins, "target");
        assertTrue(operation("plugmanvelocity load target").contains("ok=true"), console.toString());
        assertTrue(operation("plugmanvelocity reload target").contains("ok=true"), console.toString());
        assertTrue(operation("plugmanvelocity unload plugmanvelocity").contains("ok=false"), console.toString());

        event("onPreShutdown", new ProxyPreShutdownEvent());
        EnginePlugins.jar(plugins, "second");
        assertTrue(operation("plugmanvelocity load second").contains("ok=false"), results().toString());
        assertFalse(world.plugins.isLoaded("second"));
        event("onShutdown", new ProxyShutdownEvent());
        console.clear();
        type("plugmanvelocity list");
        assertEquals(1, console.size(), console.toString());
        assertEquals(List.of(), log.stream().filter(line -> line.startsWith("error")).toList());
    }

    @Test
    void theConsoleIsRedirectedAndNobodyElse() throws Exception {
        assertEquals("plugmanvelocity list", redirected(source, "plm list", false));
        assertEquals("plugmanvelocity", redirected(source, "plugman", false));
        assertEquals("glist", redirected(source, "glist", false));
        assertEquals("denied", redirected(source, "plugman list", true));
        try (var fake = new FakePlayers()) {
            assertEquals("plugman list", redirected(fake.player(PermissionFunction.ALWAYS_TRUE), "plugman list", false));
        }
    }

    @Test
    void theEndWaitsForTheEngineThreadButNotForEverAndThePluginIsToldLater() throws Exception {
        event("onInit", new ProxyInitializeEvent());
        EnginePlugins.jar(plugins, "target");
        var go = new CountDownLatch(1);
        var interrupted = new AtomicBoolean();
        EngineProbe.at("target.ctor", main -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                interrupted.set(true);
            }
            return null;
        });
        type("plugmanvelocity load target");
        EngineWorld.eventually("the constructor runs: " + console, () -> EngineProbe.trace().contains("target.ctor"));

        var start = System.nanoTime();
        event("onPreShutdown", new ProxyPreShutdownEvent());
        var pre = Duration.ofNanos(System.nanoTime() - start);
        event("onShutdown", new ProxyShutdownEvent());
        var all = Duration.ofNanos(System.nanoTime() - start);
        assertTrue(pre.compareTo(Duration.ofMillis(4500)) > 0 && pre.compareTo(Duration.ofSeconds(60)) < 0, pre.toString());
        assertTrue(all.compareTo(Duration.ofSeconds(120)) < 0, all.toString());
        assertEquals(1, log.stream().filter(line -> line.startsWith("warn")).count(), log.toString());
        go.countDown();
        EngineWorld.eventually("told: " + EngineProbe.trace(), () -> EngineProbe.trace().contains("target.shutdown"));
        assertFalse(interrupted.get());
    }

    @Test
    void preShutdownReturnsAtOnceWhenNothingRuns() throws Exception {
        event("onInit", new ProxyInitializeEvent());
        EngineWorld.eventually("started", () -> Files.exists(plugins.resolve("PlugManX/config.yml")));
        EngineWorld.eventually("ready: " + console, () -> console.toString().contains("4.3.1"));
        var start = System.nanoTime();
        event("onPreShutdown", new ProxyPreShutdownEvent());
        assertTrue(System.nanoTime() - start < 4_500_000_000L);
    }
}
