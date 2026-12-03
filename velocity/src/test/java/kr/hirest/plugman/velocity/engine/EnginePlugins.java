package kr.hirest.plugman.velocity.engine;

import com.google.inject.Inject;
import com.mojang.brigadier.CommandDispatcher;
import com.velocitypowered.api.proxy.ProxyServer;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import kr.hirest.plugman.velocity.testkit.TestJars;
import net.kyori.adventure.text.Component;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Jars of test plugins whose classes are compiled once per test JVM; the points of the plugins call {@link EngineProbe}. */
final class EnginePlugins {
    static final String MAIN = "ep.Main";
    static final String BROKEN = "ep.Broken";
    static final String BAD_LISTENER = "ep.BadListener";

    private static final Map<String, String> SOURCES = Map.of("ep/Main.java", """
        package ep;

        import com.google.inject.Inject;
        import com.mojang.brigadier.builder.LiteralArgumentBuilder;
        import com.velocitypowered.api.command.BrigadierCommand;
        import com.velocitypowered.api.command.CommandSource;
        import com.velocitypowered.api.command.SimpleCommand;
        import com.velocitypowered.api.event.Continuation;
        import com.velocitypowered.api.event.EventHandler;
        import com.velocitypowered.api.event.EventTask;
        import com.velocitypowered.api.event.PostOrder;
        import com.velocitypowered.api.event.connection.LoginEvent;
        import com.velocitypowered.api.event.Subscribe;
        import com.velocitypowered.api.event.permission.PermissionsSetupEvent;
        import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
        import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
        import com.velocitypowered.api.event.proxy.ProxyPreShutdownEvent;
        import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
        import com.velocitypowered.api.permission.PermissionFunction;
        import com.velocitypowered.api.permission.Tristate;
        import com.velocitypowered.api.plugin.PluginContainer;
        import com.velocitypowered.api.plugin.annotation.DataDirectory;
        import com.velocitypowered.api.proxy.ProxyServer;
        import java.nio.file.Path;
        import java.util.concurrent.ExecutorService;
        import java.util.concurrent.TimeUnit;
        import java.util.concurrent.atomic.AtomicInteger;
        import kr.hirest.plugman.velocity.engine.EngineProbe;
        import kr.hirest.plugman.velocity.testkit.ChainEvent;

        public final class Main {
            public static final class OwnEvent {
            }

            public final class Extra {
                @Subscribe
                public void chain(ChainEvent event) {
                    event.trace.add(id + ":extra");
                }
            }

            public final class Login {
                @Subscribe
                public void login(LoginEvent event, Continuation continuation) {
                    continuation.resume();
                }
            }

            private volatile boolean spinning = true;
            private final java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);

            private void spin() {
                var round = EngineProbe.round();
                inside.countDown();
                while (spinning && round == EngineProbe.round()) {
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }

            public final String id;
            public final Path data;
            public final ProxyServer server;
            public final PluginContainer container;
            public final ExecutorService pool;
            public final AtomicInteger ticks = new AtomicInteger();
            public volatile Object held;

            @Inject
            public Main(ProxyServer server, PluginContainer container, @DataDirectory Path data, ExecutorService pool) {
                this.server = server;
                this.container = container;
                this.data = data;
                this.pool = pool;
                id = container.getDescription().getId();
                EngineProbe.call(id, "ctor", this);
            }

            @Subscribe
            public void init(ProxyInitializeEvent event) {
                EngineProbe.call(id, "init", this);
            }

            @Subscribe(order = PostOrder.LATE)
            public EventTask initTask(ProxyInitializeEvent event) {
                return EngineProbe.task(id, "initTask", this);
            }

            @Subscribe
            public void permission(PermissionsSetupEvent event) {
                if (!EngineProbe.has(id, "permission")) return;
                EngineProbe.call(id, "permission", this);
                var given = event.getProvider();
                var wrap = EngineProbe.has(id, "wrap");
                event.setProvider(subject -> {
                    EngineProbe.call(id, "create", this);
                    var inner = given.createFunction(subject);
                    return wrap ? permission -> inner.getPermissionValue(permission) : function();
                });
            }

            @Subscribe
            public void bound(ListenerBoundEvent event) {
                EngineProbe.call(id, "bound", this);
            }

            @Subscribe
            public void preShutdown(ProxyPreShutdownEvent event) {
                EngineProbe.call(id, "preShutdown", this);
            }

            @Subscribe
            public void shutdown(ProxyShutdownEvent event) {
                EngineProbe.call(id, "shutdown", this);
            }

            @Subscribe
            public void chain(ChainEvent event) {
                event.trace.add(id);
            }

            @Subscribe
            public void own(OwnEvent event) {
            }

            public PermissionFunction function() {
                return permission -> Tristate.TRUE;
            }

            public Object call(String op, String... args) {
                var commands = server.getCommandManager();
                switch (op) {
                    case "command" -> commands.register(commands.metaBuilder(args[0]).plugin(this).build(), (SimpleCommand) invocation -> EngineProbe.call(id, "ran", this));
                    case "nobody" -> commands.register(new BrigadierCommand(LiteralArgumentBuilder.<CommandSource>literal(args[0]).executes(context -> 1)));
                    case "repeat" -> server.getScheduler().buildTask(this, () -> ticks.incrementAndGet()).repeat(10, TimeUnit.MILLISECONDS).schedule();
                    case "listen" -> server.getEventManager().register(this, new Extra());
                    case "listenContainer" -> server.getEventManager().register(container, ChainEvent.class, event -> event.trace.add(id + ":container"));
                    case "shutdownHandler" -> server.getEventManager().register(this, ProxyShutdownEvent.class, event -> EngineProbe.call(id, "ownShutdown", this));
                    case "loginTask" -> server.getEventManager().register(this, LoginEvent.class, new EventHandler<LoginEvent>() {
                        @Override
                        public void execute(LoginEvent event) {
                        }

                        @Override
                        public EventTask executeAsync(LoginEvent event) {
                            return null;
                        }
                    });
                    case "loginPlain" -> server.getEventManager().register(this, LoginEvent.class, event -> {
                    });
                    case "loginListener" -> server.getEventManager().register(this, new Login());
                    case "keep" -> kr.hirest.plugman.velocity.api.PlugManAPI.registerStateKeeper(this, out -> out.put("id", id + ticks.get()));
                    case "spin" -> {
                        new Thread(this::spin, "own-thread-of-" + id).start();
                        try {
                            inside.await();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    case "stop" -> spinning = false;
                    case "fireOwn" -> server.getEventManager().fire(new OwnEvent()).join();
                    default -> throw new IllegalArgumentException(op);
                }
                return null;
            }
        }
        """, "ep/ChildFirst.java", """
        package ep;

        import com.velocitypowered.proxy.plugin.PluginClassLoader;
        import java.net.URL;

        public class ChildFirst extends PluginClassLoader {
            public ChildFirst(URL[] urls) {
                super(urls);
            }

            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith("kr.hirest.plugman.velocity.")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    var loaded = findLoadedClass(name);
                    if (loaded != null) return loaded;
                    try {
                        return findClass(name);
                    } catch (ClassNotFoundException notInMain) {
                        return super.loadClass(name, resolve);
                    }
                }
            }
        }
        """, "ep/Broken.java", """
        package ep;

        public class Broken extends Missing {
        }
        """, "ep/Missing.java", """
        package ep;

        public class Missing {
        }
        """, "ep/BadListener.java", """
        package ep;

        import com.velocitypowered.api.event.Subscribe;

        public class BadListener {
            @Subscribe
            public void on(Missing event) {
            }
        }
        """);

    private static Path classes;

    private EnginePlugins() {
    }

    /** A plugin jar with the main class {@link #MAIN}. */
    static Path jar(Path dir, String id) throws IOException {
        return jar(dir, id + ".jar", id, MAIN, "");
    }

    /** @param more further members of the descriptor, each starting with a comma */
    static Path jar(Path dir, String file, String id, String main, String more) throws IOException {
        return TestJars.jar(dir.resolve(file), entries(id, main, more));
    }

    static Map<String, byte[]> entries(String id, String main, String more) throws IOException {
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put("velocity-plugin.json", ("{\"id\":\"" + id + "\",\"name\":\"" + id + "\",\"version\":\"1.0\",\"main\":\"" + main + "\"" + more + "}")
            .getBytes(StandardCharsets.UTF_8));
        try (var files = Files.walk(classes())) {
            for (var file : (Iterable<Path>) files::iterator) {
                if (!Files.isRegularFile(file) || file.endsWith("Missing.class") || file.endsWith("ChildFirst.class")) continue;
                entries.put(classes().relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return entries;
    }

    /** The folder with all compiled classes. */
    static synchronized Path classes() throws IOException {
        if (classes == null) classes = compile();
        return classes;
    }

    private static Path compile() throws IOException {
        var out = Files.createTempDirectory("pm-engine-fixtures");
        out.toFile().deleteOnExit();
        var path = new LinkedHashSet<>(List.of(System.getProperty("java.class.path").split(File.pathSeparator)));
        for (var type : List.of(ProxyServer.class, CommandDispatcher.class, ChainEvent.class, Component.class, Inject.class)) {
            var source = type.getProtectionDomain().getCodeSource();
            if (source == null) continue;
            try {
                path.add(Path.of(source.getLocation().toURI()).toString());
            } catch (URISyntaxException e) {
                throw new IOException(e);
            }
        }
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var units = new ArrayList<JavaFileObject>();
        SOURCES.forEach((name, text) -> units.add(new SimpleJavaFileObject(URI.create("string:///" + name), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        }));
        var options = List.of("-d", out.toString(), "-classpath", String.join(File.pathSeparator, path), "-proc:none", "--release", "25");
        if (!ToolProvider.getSystemJavaCompiler().getTask(null, null, diagnostics, options, null, units).call()) {
            throw new IOException("the test plugins do not compile: " + diagnostics.getDiagnostics());
        }
        return out;
    }
}
