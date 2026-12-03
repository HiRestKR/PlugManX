package kr.hirest.plugman.velocity.testkit;

import com.mojang.brigadier.CommandDispatcher;
import com.velocitypowered.api.proxy.ProxyServer;
import org.junit.jupiter.api.Assumptions;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Test plugins, written as source and compiled with the JDK's compiler into a folder that is not on the class path, so that
 * only a {@code PluginClassLoader} defines them (this departs from {@link TestJars}, which builds class files by hand: these
 * plugins need real handlers, commands and tasks). One folder is compiled once per test JVM and every plugin gets its own
 * class loader over it.
 *
 * <p>The plugin class {@code tp.Main} is driven through {@code call(op, args...)}; its counters are public fields.
 */
public final class Fixtures {
    private static final java.util.Map<String, String> SOURCES = new java.util.LinkedHashMap<>();

    static {
        SOURCES.put("tp/Main.java", mainSource());
        SOURCES.put("tp/Faulty.java", """
            package tp;

            import java.sql.Connection;
            import java.sql.Driver;
            import java.sql.DriverPropertyInfo;
            import java.sql.SQLFeatureNotSupportedException;
            import java.util.Properties;

            public final class Faulty implements Driver {
                static {
                    if (Boolean.getBoolean("tp.faulty")) throw new IllegalStateException("late initialisation");
                    try {
                        java.sql.DriverManager.registerDriver(new Faulty());
                    } catch (java.sql.SQLException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                }

                public Connection connect(String url, Properties info) {
                    return null;
                }

                public boolean acceptsURL(String url) {
                    return false;
                }

                public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
                    return new DriverPropertyInfo[0];
                }

                public int getMajorVersion() {
                    return 1;
                }

                public int getMinorVersion() {
                    return 0;
                }

                public boolean jdbcCompliant() {
                    return false;
                }

                public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
                    throw new SQLFeatureNotSupportedException();
                }
            }
            """);
        SOURCES.put("tp/Init.java", """
            package tp;

            import io.netty.channel.Channel;
            import io.netty.channel.ChannelInitializer;

            public final class Init extends ChannelInitializer<Channel> {
                protected void initChannel(Channel channel) {
                }
            }
            """);
        SOURCES.put("tp/SubEvent.java", """
            package tp;

            public final class SubEvent extends kr.hirest.plugman.velocity.testkit.BaseEvent {
            }
            """);
        SOURCES.put("tp/Drv.java", """
            package tp;

            import java.sql.Connection;
            import java.sql.Driver;
            import java.sql.DriverPropertyInfo;
            import java.sql.SQLFeatureNotSupportedException;
            import java.util.Properties;

            public final class Drv implements Driver {
                static {
                    try {
                        java.sql.DriverManager.registerDriver(new Drv());
                    } catch (java.sql.SQLException e) {
                        throw new ExceptionInInitializerError(e);
                    }
                    kr.hirest.plugman.velocity.testkit.InitLog.record(String.valueOf(Drv.class.getClassLoader()));
                }

                public Connection connect(String url, Properties info) {
                    return null;
                }

                public boolean acceptsURL(String url) {
                    return false;
                }

                public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {
                    return new DriverPropertyInfo[0];
                }

                public int getMajorVersion() {
                    return 1;
                }

                public int getMinorVersion() {
                    return 0;
                }

                public boolean jdbcCompliant() {
                    return false;
                }

                public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
                    throw new SQLFeatureNotSupportedException();
                }
            }
            """);
        SOURCES.put("tp/Source.java", """
            package tp;

            import java.text.MessageFormat;
            import java.util.Locale;
            import net.kyori.adventure.key.Key;
            import net.kyori.adventure.translation.Translator;

            public final class Source implements Translator {
                public Key name() {
                    return Key.key("tp", "source");
                }

                public MessageFormat translate(String key, Locale locale) {
                    return null;
                }
            }
            """);
        SOURCES.put("tp/Packet.java", """
            package tp;

            import com.velocitypowered.api.network.ProtocolVersion;
            import com.velocitypowered.proxy.connection.MinecraftSessionHandler;
            import com.velocitypowered.proxy.protocol.MinecraftPacket;
            import com.velocitypowered.proxy.protocol.ProtocolUtils;
            import io.netty.buffer.ByteBuf;

            public final class Packet implements MinecraftPacket {
                public void decode(ByteBuf buf, ProtocolUtils.Direction direction, ProtocolVersion version) {
                }

                public void encode(ByteBuf buf, ProtocolUtils.Direction direction, ProtocolVersion version) {
                }

                public boolean handle(MinecraftSessionHandler handler) {
                    return true;
                }
            }
            """);
    }

    private static String mainSource() {
        return MAIN;
    }

    private static final String MAIN = """
        package tp;

        import com.mojang.brigadier.builder.LiteralArgumentBuilder;
        import com.mojang.brigadier.tree.LiteralCommandNode;
        import com.velocitypowered.api.command.BrigadierCommand;
        import com.velocitypowered.api.command.CommandSource;
        import com.velocitypowered.api.command.SimpleCommand;
        import com.velocitypowered.api.event.Continuation;
        import com.velocitypowered.api.event.EventTask;
        import com.velocitypowered.api.event.PostOrder;
        import com.velocitypowered.api.event.Subscribe;
        import com.velocitypowered.api.proxy.ProxyServer;
        import java.util.function.Supplier;
        import com.google.common.reflect.TypeToken;
        import com.velocitypowered.api.permission.PermissionFunction;
        import com.velocitypowered.api.permission.Tristate;
        import java.sql.DriverManager;
        import net.kyori.adventure.audience.Audience;
        import net.kyori.adventure.bossbar.BossBar;
        import net.kyori.adventure.text.event.ClickCallback;
        import net.kyori.adventure.translation.GlobalTranslator;
        import java.util.concurrent.CountDownLatch;
        import java.util.concurrent.TimeUnit;
        import java.util.concurrent.atomic.AtomicBoolean;
        import java.util.concurrent.atomic.AtomicInteger;
        import kr.hirest.plugman.velocity.testkit.ChainEvent;

        public final class Main {
            public static final class OwnEvent {
            }

            /** A listener object that the plugin registers by itself, on top of the main instance that the proxy registers. */
            public final class Extra {
                @Subscribe(order = PostOrder.LATE)
                public void late(ChainEvent event) {
                    chainRuns.incrementAndGet();
                }
            }

            private final ProxyServer server;
            private final String id;
            public final AtomicInteger commandRuns = new AtomicInteger();
            public final AtomicInteger chainRuns = new AtomicInteger();
            public final AtomicInteger ownEvents = new AtomicInteger();
            public final AtomicInteger ticks = new AtomicInteger();
            public final CountDownLatch longTaskStarted = new CountDownLatch(1);
            public final AtomicBoolean longTaskInterrupted = new AtomicBoolean();
            public volatile Continuation held;
            public volatile boolean holding;
            private volatile boolean stopBusy;

            public Main(ProxyServer server, String id) {
                this.server = server;
                this.id = id;
            }

            @Subscribe(order = PostOrder.EARLY)
            public EventTask hold(ChainEvent event) {
                if (!holding) return null;
                return EventTask.withContinuation(continuation -> held = continuation);
            }

            @Subscribe(order = PostOrder.LATE)
            public void after(ChainEvent event) {
                chainRuns.incrementAndGet();
                event.trace.add(id);
            }

            @Subscribe
            public void own(OwnEvent event) {
                ownEvents.incrementAndGet();
            }

            @Subscribe
            public void sub(SubEvent event) {
                ownEvents.incrementAndGet();
            }

            public Object call(String op, Object... args) throws Exception {
                switch (op) {
                    case "listen":
                        server.getEventManager().register(this, new Extra());
                        return null;
                    case "hold":
                        holding = true;
                        return null;
                    case "fireOwn":
                        server.getEventManager().fire(new OwnEvent()).join();
                        return null;
                    case "fireSub":
                        server.getEventManager().fire(new SubEvent()).join();
                        return null;
                    case "simple":
                        simple((Boolean) args[0], args);
                        return null;
                    case "brigadier":
                        brigadier((Boolean) args[0], (String) args[1]);
                        return null;
                    case "orphan":
                        return LiteralArgumentBuilder.<CommandSource>literal((String) args[0])
                            .executes(context -> {
                                commandRuns.incrementAndGet();
                                return 1;
                            }).build();
                    case "repeat":
                        server.getScheduler().buildTask(this, () -> ticks.incrementAndGet()).repeat(10, TimeUnit.MILLISECONDS).schedule();
                        return null;
                    case "later":
                        server.getScheduler().buildTask(this, () -> ticks.incrementAndGet()).delay(1, TimeUnit.HOURS).schedule();
                        return null;
                    case "long":
                        server.getScheduler().buildTask(this, () -> {
                            longTaskStarted.countDown();
                            try {
                                Thread.sleep(60_000);
                            } catch (InterruptedException e) {
                                longTaskInterrupted.set(true);
                            }
                        }).schedule();
                        return null;
                    case "busy": {
                        var thread = new Thread(this::spin, "tp-busy-" + id);
                        thread.setDaemon(true);
                        thread.start();
                        return null;
                    }
                    case "stopBusy":
                        stopBusy = true;
                        return null;
                    case "driver":
                        Class.forName("tp.Drv", true, getClass().getClassLoader());
                        return null;
                    case "drivers": {
                        var found = 0;
                        for (var drivers = DriverManager.getDrivers(); drivers.hasMoreElements(); ) {
                            if (drivers.nextElement() instanceof Drv) found++;
                        }
                        return found;
                    }
                    case "click": {
                        ClickCallback<Audience> callback = audience -> {
                        };
                        return callback;
                    }
                    case "translator": {
                        var source = new Source();
                        GlobalTranslator.translator().addSource(source);
                        return source;
                    }
                    case "adapter": {
                        var manager = server.getEventManager();
                        java.util.function.Predicate<java.lang.reflect.Method> filter = method -> false;
                        java.util.function.BiConsumer<java.lang.reflect.Method, java.util.List<String>> validator = (method, errors) -> {
                        };
                        java.util.function.Function<Runnable, java.util.function.BiFunction<Object, Object, EventTask>> builder = function -> (listener, event) -> null;
                        manager.getClass().getMethod("registerHandlerAdapter", String.class, java.util.function.Predicate.class,
                            java.util.function.BiConsumer.class, TypeToken.class, java.util.function.Function.class)
                            .invoke(manager, "tp-" + id, filter, validator, new TypeToken<Runnable>() {
                            }, builder);
                        return null;
                    }
                    case "permission": {
                        PermissionFunction function = permission -> Tristate.TRUE;
                        return function;
                    }
                    case "barListener":
                        return new BossBar.Listener() {
                        };
                    case "packet": {
                        Supplier<Object> supplier = Packet::new;
                        return new Object[] {Packet.class, supplier};
                    }
                    case "tree": {
                        var builder = LiteralArgumentBuilder.<CommandSource>literal((String) args[0]).executes(context -> {
                            commandRuns.incrementAndGet();
                            return 1;
                        });
                        builder.then((com.mojang.brigadier.tree.CommandNode<CommandSource>) args[1]);
                        return builder.build();
                    }
                    case "predicate": {
                        java.util.function.Predicate<CommandSource> predicate = source -> true;
                        return predicate;
                    }
                    case "redirectTo": {
                        var command = new BrigadierCommand(LiteralArgumentBuilder.<CommandSource>literal((String) args[0])
                            .redirect((com.mojang.brigadier.tree.CommandNode<CommandSource>) args[1]));
                        server.getCommandManager().register(server.getCommandManager().metaBuilder(command).plugin(this).build(), command);
                        return null;
                    }
                    case "brigadierGate": {
                        @SuppressWarnings("unchecked")
                        var gate = (java.util.function.Predicate<CommandSource>) args[1];
                        var command = new BrigadierCommand(LiteralArgumentBuilder.<CommandSource>literal((String) args[0]).requires(gate)
                            .then(LiteralArgumentBuilder.<CommandSource>literal("go").executes(context -> {
                                commandRuns.incrementAndGet();
                                return 1;
                            })));
                        server.getCommandManager().register(server.getCommandManager().metaBuilder(command).plugin(this).build(), command);
                        return null;
                    }
                    case "brigadierMixed": {
                        var command = new BrigadierCommand(LiteralArgumentBuilder.<CommandSource>literal((String) args[0])
                            .then(LiteralArgumentBuilder.<CommandSource>literal("go").executes(context -> {
                                commandRuns.incrementAndGet();
                                return 1;
                            })).then((com.mojang.brigadier.tree.CommandNode<CommandSource>) args[1]));
                        server.getCommandManager().register(server.getCommandManager().metaBuilder(command).plugin(this).build(), command);
                        return null;
                    }
                    case "clickHolding": {
                        Object held = args[0];
                        ClickCallback<Audience> callback = audience -> held.hashCode();
                        return callback;
                    }
                    case "busyNamed": {
                        var thread = new Thread(this::spin, (String) args[0]);
                        thread.setDaemon(true);
                        thread.start();
                        return null;
                    }
                    case "faulty":
                        Class.forName("tp.Faulty", true, getClass().getClassLoader());
                        return null;
                    case "loadFaulty":
                        Class.forName("tp.Faulty", false, getClass().getClassLoader());
                        return null;
                    case "bareChild":
                        return LiteralArgumentBuilder.<CommandSource>literal((String) args[0]).requires(source -> true).build();
                    case "brigadierWith": {
                        var builder = LiteralArgumentBuilder.<CommandSource>literal((String) args[0]).requires(source -> true).executes(context -> {
                            commandRuns.incrementAndGet();
                            return 1;
                        });
                        builder.then((com.mojang.brigadier.tree.CommandNode<CommandSource>) args[1]);
                        var command = new BrigadierCommand(builder);
                        server.getCommandManager().register(server.getCommandManager().metaBuilder(command).plugin(this).build(), command);
                        return null;
                    }
                    case "listenVia":
                        server.getEventManager().register((com.velocitypowered.api.plugin.PluginContainer) args[0], new Extra());
                        return null;
                    case "laterVia":
                        server.getScheduler().buildTask(args[0], () -> ticks.incrementAndGet()).delay(1, TimeUnit.HOURS).schedule();
                        return null;
                    case "clickFiltered": {
                        ClickCallback<Audience> base = audience -> {
                        };
                        return base.filter(audience -> true);
                    }
                    case "initializer":
                        return new Init();
                    case "busyAnon": {
                        var thread = new Thread(this::spin, "w-" + System.nanoTime());
                        thread.setContextClassLoader(getClass().getClassLoader());
                        thread.setDaemon(true);
                        thread.start();
                        return null;
                    }
                    default:
                        throw new IllegalArgumentException(op);
                }
            }

            private void spin() {
                while (!stopBusy) {
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }

            private void simple(boolean withPlugin, Object[] args) {
                var builder = server.getCommandManager().metaBuilder((String) args[1]);
                for (var i = 2; i < args.length; i++) builder.aliases((String) args[i]);
                if (withPlugin) builder.plugin(this);
                server.getCommandManager().register(builder.build(), (SimpleCommand) invocation -> commandRuns.incrementAndGet());
            }

            private void brigadier(boolean withPlugin, String name) {
                var command = new BrigadierCommand(LiteralArgumentBuilder.<CommandSource>literal(name)
                    .requires(source -> true)
                    .executes(context -> {
                        commandRuns.incrementAndGet();
                        return 1;
                    }));
                var builder = server.getCommandManager().metaBuilder(command);
                if (withPlugin) builder.plugin(this);
                server.getCommandManager().register(builder.build(), command);
            }
        }
        """;

    private static Path classes;

    private Fixtures() {
    }

    /** Skips the calling test or class when the test JVM has no Java compiler. */
    public static void require() {
        Assumptions.assumeTrue(ToolProvider.getSystemJavaCompiler() != null, "the test JVM has no Java compiler");
    }

    /** The folder with the compiled test plugin classes. */
    public static synchronized Path classes() throws IOException {
        if (classes == null) classes = compile();
        return classes;
    }

    private static Path compile() throws IOException {
        var out = Files.createTempDirectory("pm-fixtures");
        out.toFile().deleteOnExit();
        var path = new LinkedHashSet<String>(List.of(System.getProperty("java.class.path").split(File.pathSeparator)));
        for (var type : List.of(ProxyServer.class, CommandDispatcher.class, ChainEvent.class, BaseEvent.class, com.google.common.collect.ImmutableList.class,
            net.kyori.adventure.text.Component.class)) {
            var source = type.getProtectionDomain().getCodeSource();
            if (source == null) continue;
            try {
                path.add(Path.of(source.getLocation().toURI()).toString());
            } catch (java.net.URISyntaxException e) {
                throw new IOException(e);
            }
        }
        try {
            path.add(Path.of(ProxyJar.type("protocol.MinecraftPacket").getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
        } catch (ReflectiveOperationException | java.net.URISyntaxException e) {
            throw new IOException(e);
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        var units = new java.util.ArrayList<JavaFileObject>();
        SOURCES.forEach((name, text) -> units.add(new SimpleJavaFileObject(URI.create("string:///" + name), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return text;
            }
        }));
        var options = List.of("-d", out.toString(), "-classpath", String.join(File.pathSeparator, path), "-proc:none", "--release", "25");
        var ok = compiler.getTask(null, null, diagnostics, options, null, units).call();
        if (!ok) throw new IOException("the test plugin does not compile: " + diagnostics.getDiagnostics());
        return out;
    }
}
