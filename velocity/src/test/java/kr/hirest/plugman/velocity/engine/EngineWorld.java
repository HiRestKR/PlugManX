package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.proxy.ListenerBoundEvent;
import com.velocitypowered.api.network.ListenerType;
import com.velocitypowered.api.plugin.PluginContainer;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.LoadedPlugin;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.velocity.clean.CleanLog;
import kr.hirest.plugman.velocity.clean.Cleaners;
import kr.hirest.plugman.velocity.clean.Drain;
import kr.hirest.plugman.velocity.clean.ExecutorRetirer;
import kr.hirest.plugman.velocity.platform.ClassIndex;
import kr.hirest.plugman.velocity.platform.PluginInfos;
import kr.hirest.plugman.velocity.platform.ProxyPhase;
import kr.hirest.plugman.velocity.platform.VelocityJarInspector;
import kr.hirest.plugman.velocity.platform.VelocityLinkage;
import kr.hirest.plugman.velocity.platform.VelocityTasks;
import kr.hirest.plugman.velocity.testkit.ChainEvent;
import kr.hirest.plugman.velocity.testkit.ProxyWorld;

import java.lang.ref.WeakReference;
import java.net.InetSocketAddress;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The parts of the engine over a {@link ProxyWorld}, with a real engine thread and short timeouts. */
final class EngineWorld implements AutoCloseable {
    static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);

    final ProxyWorld proxy;
    final Path plugins;
    final VelocityTasks tasks;
    final List<Throwable> taskFailures = new CopyOnWriteArrayList<>();
    final List<String> notes = new CopyOnWriteArrayList<>();
    final EngineEnv env;
    final VelocityJarPreparer preparer;
    final LabelGuards guards;
    final TargetedEvents events;
    final Permissions permissions;
    final Teardown teardown;
    final VelocityLoader loader;
    final ClassIndex index = new ClassIndex();
    final PluginInfos infos;
    final VelocityEngine engine;
    final List<Integer> resends = new CopyOnWriteArrayList<>();
    volatile boolean debug;
    final List<String> debugLines = new CopyOnWriteArrayList<>();
    volatile ProxyPhase phase = ProxyPhase.RUNNING;
    /** When set, answers instead of the real linkage. */
    volatile Linkage linkage;

    EngineWorld(Path plugins) throws Exception {
        EngineProbe.reset();
        proxy = ProxyWorld.create();
        this.plugins = plugins;
        tasks = new VelocityTasks(taskFailures::add);
        var timeouts = new Timeouts(Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(6), Duration.ofSeconds(2),
            Duration.ofSeconds(2), Duration.ofMillis(50), List.of(Duration.ofMillis(80), Duration.ofMillis(400)));
        env = new EngineEnv(proxy.server, proxy.internals, quickCleaners(proxy), tasks, plugins,
            () -> List.of(new ListenerBoundEvent(new InetSocketAddress("127.0.0.1", 25565), ListenerType.MINECRAFT)), () -> phase, new kr.hirest.plugman.velocity.platform.LoadingPlugin(),
            reason -> reason.key().path() + reason.args(), notes::add,
            new DebugSteps(() -> debug, reason -> reason.args().get(0) + " " + reason.args().get(1) + " " + reason.args().get(2), debugLines::add), timeouts);
        var javaLoader = proxy.internals.plugins().newLoader(proxy.server, plugins);
        preparer = new VelocityJarPreparer(env, javaLoader);
        guards = new LabelGuards(env);
        events = new TargetedEvents(proxy.internals.events(), proxy.events, tasks);
        permissions = new Permissions(env, events);
        teardown = new Teardown(env, events, permissions);
        loader = new VelocityLoader(env, javaLoader, events, permissions, teardown, guards);
        infos = new PluginInfos(proxy.plugins, proxy.commands, List::of, Path.of("proxy.jar"), Instant.EPOCH);
        Linkage real = new VelocityLinkage(proxy.plugins, proxy.internals.plugins(), index, tasks);
        engine = new VelocityEngine(env, infos, index, (target, jar, all) -> (linkage == null ? real : linkage).users(target, jar, all),
            new VelocityJarInspector(), server -> {
                resends.add(server.getAllPlayers().size());
                return new CommandTrees.Sent(0, server.getAllPlayers().size());
            });
    }

    /** The cleaners with short waits. */
    private static Cleaners quickCleaners(ProxyWorld proxy) {
        var c = Cleaners.create(proxy.internals, proxy.server);
        return new Cleaners(c.internals(), c.commands(), c.listeners(), c.caches(), c.tasks(),
            new ExecutorRetirer(proxy.internals, proxy.plugins, Duration.ofSeconds(2)), c.registries(), c.permissions(), c.packets(), c.statics(),
            c.jdbc(), new Drain(Duration.ofMillis(100), Duration.ofMillis(100)), c.initializers());
    }

    // ---- through the engine ----

    LoadedPlugin up(Path jar) throws Exception {
        var prepared = engine.prepare(jar, PLAIN).get(60, TimeUnit.SECONDS);
        var scopes = new RecordedScopes();
        return onEngine(() -> engine.load(prepared, PLAIN, scopes));
    }

    UnloadTicket down(String id) throws Exception {
        return down(id, new RecordedScopes());
    }

    UnloadTicket down(String id, RecordedScopes scopes) throws Exception {
        try {
            return onEngine(() -> engine.unload(new PluginId(id), scopes));
        } finally {
            assertEquals(List.of(), scopes.stillOpen());
        }
    }

    FinishReport end() throws Exception {
        return onEngine(() -> engine.finishOperation(new RecordedScopes()));
    }

    /** Runs on the engine thread and waits; an exception comes out as it was thrown. */
    <T> T onEngine(Callable<T> work) throws Exception {
        var result = new CompletableFuture<T>();
        tasks.main(() -> {
            try {
                result.complete(work.call());
            } catch (Throwable thrown) {
                result.completeExceptionally(thrown);
            }
        });
        try {
            return result.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) throw error;
            throw (Exception) e.getCause();
        }
    }

    VelocityPreparedJar prepare(Path jar) throws EngineException {
        return VelocityJarPreparer.own(preparer.prepare(jar));
    }

    LoadedPlugin load(Path jar) throws Exception {
        return load(prepare(jar), new RecordedScopes());
    }

    LoadedPlugin load(VelocityPreparedJar prepared, RecordedScopes scopes) throws Exception {
        try {
            return onEngine(() -> loader.load(prepared, PLAIN, scopes));
        } finally {
            assertEquals(List.of(), scopes.stillOpen());
        }
    }

    /** The end of an operation, as {@code finishOperation} does it for the aliases. */
    CleanLog finish() throws Exception {
        var log = ProxyWorld.log();
        onEngine(() -> {
            guards.finish(log);
            return null;
        });
        return log;
    }

    PluginContainer container(String id) {
        return proxy.plugins.getPlugin(id).orElseThrow();
    }

    Object main(String id) {
        return container(id).getInstance().orElseThrow();
    }

    static Object call(Object main, String op, String... args) throws Exception {
        return main.getClass().getMethod("call", String.class, String[].class).invoke(main, op, args);
    }

    static Object field(Object main, String name) throws Exception {
        return main.getClass().getField(name).get(main);
    }

    List<String> fireChain() throws Exception {
        return proxy.events.fire(new ChainEvent()).get(60, TimeUnit.SECONDS).trace;
    }

    /** Everything of the proxy that an operation may change, by identity. */
    Map<String, Object> snapshot() {
        var map = new TreeMap<String, Object>();
        var h = proxy.internals;
        h.commands().commandMetas(proxy.commands).forEach((alias, meta) -> map.put("meta " + alias, System.identityHashCode(meta)));
        for (var node : h.commands().dispatcher(proxy.commands).getRoot().getChildren()) map.put("node " + node.getName(), System.identityHashCode(node));
        for (var container : h.plugins().plugins(proxy.plugins)) map.put("plugin " + container.getDescription().getId(), System.identityHashCode(container));
        var byId = h.plugins().pluginsById(proxy.plugins);
        synchronized (byId) {
            byId.forEach((id, container) -> map.put("id " + id, System.identityHashCode(container)));
        }
        map.put("instances", h.plugins().pluginInstances(proxy.plugins).size());
        var handlers = new ArrayList<Integer>();
        for (var registration : h.events().handlersByType(proxy.events).values()) handlers.add(System.identityHashCode(registration));
        handlers.sort(null);
        map.put("handlers", handlers);
        map.put("tasks", h.schedulers().tasksByPlugin(proxy.scheduler).size());
        var loaders = new ArrayList<Integer>();
        for (var loader : h.plugins().loaders()) loaders.add(System.identityHashCode(loader));
        map.put("loaders", loaders);
        return map;
    }

    /** Waits until something is true; the engine thread and the plugins' threads need a moment. */
    static void eventually(String what, Callable<Boolean> condition) throws Exception {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!condition.call()) {
            assertTrue(System.nanoTime() < deadline, "never: " + what);
            Thread.sleep(10);
        }
    }

    /** Before a test fills the heap: nothing of the engine may run meanwhile and meet the full heap. */
    void letLatePassesEnd() throws Exception {
        Thread.sleep(600);
        onEngine(() -> null);
    }

    /** The end of a test: a scan that still reads the jars ends soon, a loader that was never closed does not. */
    static void deleteJars(Path folder) throws Exception {
        try (var files = Files.list(folder)) {
            for (var jar : files.filter(file -> file.toString().endsWith(".jar")).toList()) {
                eventually(jar + " is free", () -> {
                    try {
                        return Files.deleteIfExists(jar) || true;
                    } catch (IOException open) {
                        return false;
                    }
                });
            }
        }
    }

    static WeakReference<ClassLoader> loaderOf(Object main) {
        return new WeakReference<>(main.getClass().getClassLoader());
    }

    @Override
    public void close() throws Exception {
        EngineProbe.reset();
        for (var container : proxy.plugins.getPlugins()) {
            var pool = proxy.internals.plugins().service(container);
            if (pool != null) pool.shutdownNow();
            var loader = container.getInstance().map(instance -> instance.getClass().getClassLoader()).orElse(null);
            if (loader instanceof AutoCloseable closeable && proxy.internals.plugins().isPluginLoader(loader)) closeable.close();
        }
        tasks.close(Duration.ofSeconds(5));
        proxy.close();
        assertEquals(List.of(), taskFailures);
    }
}
