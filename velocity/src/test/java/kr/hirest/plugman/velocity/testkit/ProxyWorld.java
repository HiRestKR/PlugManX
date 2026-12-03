package kr.hirest.plugman.velocity.testkit;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.permission.PermissionFunction;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.ConsoleCommandSource;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.Scheduler;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.internals.ConcurrentRegistries;
import kr.hirest.plugman.velocity.internals.VelocityInternals;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A proxy in this JVM: the real plugin manager, event manager, command manager and scheduler of the proxy jar, wired as at
 * start (the registries swapped by {@link ConcurrentRegistries}, the virtual {@code velocity} plugin registered), with test
 * plugins from {@link Fixtures} loaded through the real {@code PluginClassLoader}. No socket, no player.
 */
public final class ProxyWorld {
    /** A loaded test plugin. Holding it keeps the plugin and its loader alive. */
    public record Loaded(PluginContainer container, Object instance) {
    }

    public final VelocityInternals internals;
    public final PluginManager plugins;
    public final EventManager events;
    public final CommandManager commands;
    public final Scheduler scheduler;
    public final ProxyServer server;
    public final CommandSource console;
    public final PluginContainer virtual;
    private final List<WeakReference<PluginContainer>> loaded = new ArrayList<>();
    /** The players that {@code getAllPlayers} answers; see {@link FakePlayers}. */
    public final List<Player> players = new CopyOnWriteArrayList<>();
    /** When set, the console that {@code getConsoleCommandSource} answers instead of the default stand-in. */
    public volatile ConsoleCommandSource realConsole;

    private ProxyWorld(VelocityInternals internals, PluginManager plugins, EventManager events, CommandManager commands, Scheduler scheduler,
                       ProxyServer server, CommandSource console, PluginContainer virtual) {
        this.internals = internals;
        this.plugins = plugins;
        this.events = events;
        this.commands = commands;
        this.scheduler = scheduler;
        this.server = server;
        this.console = console;
        this.virtual = virtual;
    }

    /** Skips the test when there is no proxy jar or no compiler. */
    public static ProxyWorld create() throws Exception {
        ProxyJar.require();
        Fixtures.require();
        var internals = VelocityInternals.resolve(ProxyJar.loader());
        var pm = ProxyJar.pluginManager();
        var registrar = ProxyJar.registrar();
        var eventType = ProxyJar.type("event.VelocityEventManager");
        var em = (EventManager) eventType.getConstructor(PluginManager.class).newInstance(pm);
        var cm = (CommandManager) ProxyJar.type("command.VelocityCommandManager").getConstructor(eventType, PluginManager.class).newInstance(em, pm);
        var scheduler = (Scheduler) ProxyJar.type("scheduler.VelocityScheduler").getConstructor(PluginManager.class).newInstance(pm);
        assertTrue(ConcurrentRegistries.install(internals, pm, registrar, em).ok());
        var virtual = internals.plugins().newContainer(new Fakes.Description("velocity"));
        virtual.getClass().getMethod("setInstance", Object.class).invoke(virtual, internals.plugins().virtualPlugin());
        internals.plugins().registerPlugin(pm, virtual);
        var consoleType = ProxyJar.type("console.VelocityConsole");
        var console = (ConsoleCommandSource) allocate(consoleType);
        var function = consoleType.getDeclaredField("permissionFunction");
        function.setAccessible(true);
        function.set(console, PermissionFunction.ALWAYS_TRUE);
        var world = new ProxyWorld[1];
        var server = (ProxyServer) Proxy.newProxyInstance(ProxyWorld.class.getClassLoader(), new Class<?>[] {ProxyServer.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getPluginManager" -> pm;
            case "getCommandManager" -> cm;
            case "getEventManager" -> em;
            case "getScheduler" -> scheduler;
            case "getChannelRegistrar" -> registrar;
            case "getConsoleCommandSource" -> world[0].realConsole != null ? world[0].realConsole : console;
            case "getAllPlayers" -> world[0].players;
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "ProxyServer(test)";
            default -> defaultValue(method.getReturnType(), false);
        });
        world[0] = new ProxyWorld(internals, pm, em, cm, scheduler, server, console, virtual);
        return world[0];
    }

    /**
     * Loads {@code tp.Main} in a new {@code PluginClassLoader} and registers it as plugin {@code id}, as the proxy does
     * (the loader joins the loader set, the instance is set on the container, the container is registered, the {@code @Subscribe}
     * methods of the main instance are registered).
     */
    public Loaded load(String id, String... provided) throws Exception {
        return load(new Fakes.Description(id, "1.0", null, List.of(), List.of(), List.of(provided), null));
    }

    /** Like {@link #load}, with a display name (the proxy names the threads of a plugin's executor after it). */
    public Loaded loadNamed(String id, String displayName) throws Exception {
        return load(new NamedDescription(new Fakes.Description(id, "1.0", null, List.of(), List.of(), List.of(), null), displayName));
    }

    private Loaded load(PluginDescription description) throws Exception {
        var loaderType = ProxyJar.type("plugin.PluginClassLoader");
        var loader = (URLClassLoader) loaderType.getConstructor(URL[].class).newInstance((Object) new URL[] {Fixtures.classes().toUri().toURL()});
        loaderType.getMethod("addToClassloaders").invoke(loader);
        var instance = loader.loadClass("tp.Main").getConstructor(ProxyServer.class, String.class).newInstance(server, description.getId());
        var container = internals.plugins().newContainer(description);
        container.getClass().getMethod("setInstance", Object.class).invoke(container, instance);
        internals.plugins().registerPlugin(plugins, container);
        internals.events().registerInternally(events, container, instance);
        loaded.add(new WeakReference<>(container));
        return new Loaded(container, instance);
    }

    /** Calls {@code tp.Main.call(op, args)} on the plugin's own thread of the caller. */
    public Object call(Loaded plugin, String op, Object... args) throws Exception {
        try {
            return plugin.instance().getClass().getMethod("call", String.class, Object[].class).invoke(plugin.instance(), op, args);
        } catch (InvocationTargetException failed) {
            if (failed.getCause() instanceof Exception exception) throw exception;
            throw failed;
        }
    }

    /** A public field of {@code tp.Main}. */
    public Object field(Loaded plugin, String name) throws Exception {
        return plugin.instance().getClass().getField(name).get(plugin.instance());
    }

    public void set(Loaded plugin, String name, Object value) throws Exception {
        plugin.instance().getClass().getField(name).set(plugin.instance(), value);
    }

    public int number(Loaded plugin, String counter) throws Exception {
        return ((AtomicInteger) field(plugin, counter)).get();
    }

    /** Runs a command line as the console, as the proxy does without events. */
    public boolean execute(String line) throws Exception {
        return Boolean.TRUE.equals(commands.executeImmediatelyAsync(console, line).get(60, TimeUnit.SECONDS));
    }

    /**
     * Ends what the world started: the plugin pools that exist (never creating one), the pool of the virtual plugin and the
     * scheduler's threads, so that no task or thread of one test runs into the next.
     */
    public void close() throws Exception {
        var all = new ArrayList<PluginContainer>();
        all.add(virtual);
        for (var reference : loaded) {
            var container = reference.get();
            if (container != null) all.add(container);
        }
        for (var container : all) {
            var pool = internals.plugins().service(container);
            if (pool != null) pool.shutdownNow();
        }
        scheduler.getClass().getMethod("shutdown").invoke(scheduler);
    }

    public static CleanLog log() {
        return new CleanLog(reason -> reason.key().path() + reason.args());
    }

    /** An instance of a proxy class made without running a constructor. */
    public static Object allocate(Class<?> type) throws ReflectiveOperationException {
        var unsafeType = Class.forName("sun.misc.Unsafe");
        var field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return unsafeType.getMethod("allocateInstance", Class.class).invoke(field.get(null), type);
    }

    static Object defaultValue(Class<?> type, boolean flag) {
        if (type == boolean.class) return flag;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return (char) 0;
        return null;
    }
}
