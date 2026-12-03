package kr.hirest.plugman.velocity.engine;

import com.velocitypowered.api.event.Subscribe;
import kr.hirest.plugman.velocity.api.HandedState;
import kr.hirest.plugman.velocity.api.PlugManAPI;
import kr.hirest.plugman.velocity.api.PlugManBridge;
import kr.hirest.plugman.velocity.api.PlugManPostOperationEvent;
import kr.hirest.plugman.velocity.api.PlugManPreOperationEvent;
import kr.hirest.plugman.velocity.testkit.Collect;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The public API, used by real plugins during real operations of core. */
class PlugManApiTest extends CoreRig {
    private final List<String> seen = new CopyOnWriteArrayList<>();

    private static String values(Object main) {
        return PlugManAPI.handedState(main).map(state -> state.fromVersion() + " " + state.afterRollback() + " " + state.get("id").orElse("-")).orElse("nothing");
    }

    private ClassLoader loader() {
        return main().getClass().getClassLoader();
    }

    private void loadTarget() throws Exception {
        EnginePlugins.jar(plugins, "target");
        start(true);
        assertTrue(operation("load target").contains("ok=true"), console.toString());
    }

    private void listen(String id) throws Exception {
        EnginePlugins.jar(plugins, id);
        assertTrue(operation("load " + id).contains("ok=true"), console.toString());
        var listener = proxy.plugins.getPlugin(id).orElseThrow().getInstance().orElseThrow();
        proxy.events.register(listener, PlugManPreOperationEvent.class, event -> seen.add("pre " + event.operation() + event.plugins() + event.data() + event.force()));
        proxy.events.register(listener, PlugManPostOperationEvent.class, event -> seen.add("post " + event.operation() + event.plugins() + event.success()
            + event.rolledBack() + event.failedPlugin().orElse("-") + event.failedStep().orElse("-")));
    }

    @Test
    void theNextInstanceFindsTheValuesInItsConstructorAndItsInitAndInThePostEventOnly() throws Exception {
        loadTarget();
        EngineWorld.call(main(), "keep");
        var kept = new AtomicReference<HandedState>();
        var old = loader();
        EngineProbe.at("target.ctor", main -> {
            assertEquals(Optional.empty(), PlugManBridge.stateKeeper(old), "dropped with its plugin, not at the end");
            kept.set(PlugManAPI.handedState(main).orElse(null));
            return seen.add("ctor " + values(main));
        });
        EngineProbe.at("target.init", main -> seen.add("init " + values(main) + ", a stranger " + values(this)));
        EnginePlugins.jar(plugins, "other");
        assertTrue(operation("load other").contains("ok=true"));
        var other = proxy.plugins.getPlugin("other").orElseThrow().getInstance().orElseThrow();
        proxy.events.register(other, PlugManPostOperationEvent.class, event -> seen.add("post " + values(main()) + ", other " + values(other)));

        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        assertEquals(List.of("ctor 1.0 false target0", "init 1.0 false target0, a stranger nothing", "post 1.0 false target0, other nothing"), List.copyOf(seen));
        assertEquals("nothing", values(main()), "the hand-over is over");
        assertEquals(Optional.empty(), kept.get().get("id"), "a kept object reads empty");
        assertEquals(Optional.empty(), PlugManBridge.stateKeeper(loader()), "the new instance has not registered");
    }

    @Test
    void theOldJarFindsItsOwnValuesAfterARollback() throws Exception {
        loadTarget();
        EngineWorld.eventually("stored", () -> core.store().running(TARGET).isPresent());
        EngineWorld.call(main(), "keep");
        var starts = new AtomicInteger();
        EngineProbe.at("target.init", main -> {
            seen.add(PlugManAPI.handedState(main).flatMap(state -> state.get("id")).orElse("nothing").toString());
            if (starts.incrementAndGet() == 1) throw new IllegalStateException("no");
            return null;
        });
        listen("other");
        var other = proxy.plugins.getPlugin("other").orElseThrow().getInstance().orElseThrow();
        proxy.events.register(other, PlugManPostOperationEvent.class, event -> seen.add(values(main())));
        seen.clear();
        assertTrue(operation("reload target").contains("rolledBack=true"), console.toString());
        seen.removeIf(line -> line.startsWith("pre ") || line.startsWith("post "));
        assertEquals(List.of("target0", "target0", "1.0 true target0"), List.copyOf(seen));
    }

    @Test
    void whoMayRegister() throws Exception {
        loadTarget();
        var container = proxy.plugins.getPlugin("target").orElseThrow();
        assertFalse(PlugManAPI.registerStateKeeper(null, out -> {
        }));
        assertFalse(PlugManAPI.registerStateKeeper(main(), null));
        assertFalse(PlugManAPI.registerStateKeeper("text", out -> {
        }));
        assertFalse(PlugManAPI.registerStateKeeper(proxy.server, out -> {
        }));
        assertTrue(PlugManAPI.registerStateKeeper(container, out -> {
        }));
        assertFalse(PlugManAPI.registerStateKeeper(main(), out -> {
        }), "the instance and the container are one plugin");
        assertEquals(Optional.empty(), PlugManAPI.handedState(null));
        assertEquals(Optional.empty(), PlugManAPI.handedState("text"));
        assertEquals(2, PlugManAPI.apiVersion());
    }

    @Test
    void aKeeperThatThrowsHandsOverNothingAndIsReported() throws Exception {
        loadTarget();
        PlugManAPI.registerStateKeeper(main(), out -> {
            out.put("id", "half");
            throw new IllegalStateException("cannot save");
        });
        EngineProbe.at("target.init", main -> seen.add(values(main)));
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        assertEquals(List.of("nothing"), List.copyOf(seen));
        EngineWorld.eventually("reported: " + console, () -> console.toString().contains("cannot save"));
    }

    @Test
    void aKeeperThatHangsHandsOverNothingAndCannotWriteLater() throws Exception {
        loadTarget();
        var go = new CountDownLatch(1);
        var late = new AtomicReference<Throwable>();
        var thread = new AtomicReference<String>();
        PlugManAPI.registerStateKeeper(main(), out -> {
            thread.set(Thread.currentThread().getName());
            out.put("id", "half");
            try {
                go.await();
                out.put("more", 1);
            } catch (Throwable thrown) {
                late.set(thrown);
            }
        });
        EngineProbe.at("target.init", main -> seen.add(values(main)));
        EngineProbe.at("target.shutdown", main -> {
            go.countDown();
            return null;
        });
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        EngineWorld.eventually("refused", () -> late.get() instanceof IllegalStateException thrown && thrown.getMessage().contains("time to save"));
        assertEquals(List.of("nothing"), List.copyOf(seen));
        assertTrue(thread.get().startsWith("target - Task Executor"), thread.get());
        assertTrue(console.toString().contains("StateKeeper"), console.toString());
    }

    @Test
    void oneEventBeforeAndOneAfterEachOperation() throws Exception {
        loadTarget();
        listen("other");
        EngineProbe.at("target.preShutdown", main -> seen.add("down"));
        EngineProbe.at("target.ctor", main -> seen.add("up " + PlugManAPI.isOperationRunning()));
        assertTrue(operation("reload target --force").contains("ok=true"), console.toString());
        assertEquals(List.of("pre reload[target]falsetrue", "down", "up true", "post reload[target]truefalse--"), List.copyOf(seen));
        EngineWorld.eventually("the operation is over", () -> !PlugManAPI.isOperationRunning());
        seen.clear();
        EngineProbe.at("target.init", main -> {
            throw new IllegalStateException("no");
        });
        EngineWorld.eventually("stored", () -> core.store().running(TARGET).isPresent());
        operation("reload target");
        assertEquals("post reload[target]falsefalsetargetenable", seen.getLast());
        seen.clear();
        operation("unload velocity");
        assertEquals(List.of(), List.copyOf(seen), "a refused operation has no events");
    }

    /** Not asynchronous: the proxy runs it on the thread that fires the event. */
    public static final class Hanging {
        private final CountDownLatch go;

        Hanging(CountDownLatch go) {
            this.go = go;
        }

        @Subscribe(async = false)
        public void after(PlugManPostOperationEvent event) throws InterruptedException {
            go.await();
        }
    }

    @Test
    void listenersThatHangOrThrowDoNotStopTheOperation() throws Exception {
        loadTarget();
        EnginePlugins.jar(plugins, "other");
        assertTrue(operation("load other").contains("ok=true"), console.toString());
        var other = proxy.plugins.getPlugin("other").orElseThrow().getInstance().orElseThrow();
        var go = new CountDownLatch(1);
        proxy.events.register(other, PlugManPreOperationEvent.class, event -> {
            throw new IllegalStateException("not me");
        });
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        proxy.events.register(other, new Hanging(go));
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        go.countDown();
        assertTrue(console.toString().contains("PlugManPostOperationEvent"), console.toString());
    }

    @Test
    void aKeeperIsDroppedWhenItsPluginGoesHoweverItGoes() throws Exception {
        loadTarget();
        var loaders = new ArrayList<ClassLoader>();
        for (var down : List.of("disable target", "unload target")) {
            loaders.add(loader());
            EngineWorld.call(main(), "keep");
            assertTrue(PlugManBridge.stateKeeper(loader()).isPresent());
            assertTrue(operation(down).contains("ok=true"), console.toString());
            assertTrue(operation(down.startsWith("disable") ? "enable target" : "load target").contains("ok=true"), console.toString());
        }
        operation("unload target");
        EngineProbe.at("target.ctor", main -> {
            loaders.add(main.getClass().getClassLoader());
            EngineWorld.call(main, "keep");
            throw new IllegalStateException("no");
        });
        assertTrue(operation("load target").contains("ok=false"), console.toString());
        assertEquals(3, loaders.size());
        for (var loader : loaders) assertEquals(Optional.empty(), PlugManBridge.stateKeeper(loader));
    }

    @Test
    void theEndOfAnOperationDropsTheKeepersOfPluginsThatAreNotThere() throws Exception {
        loadTarget();
        try (var loader = new java.net.URLClassLoader(new java.net.URL[] {EnginePlugins.classes().toUri().toURL()}, getClass().getClassLoader())) {
            var stranger = loader.loadClass("ep.Missing").getConstructor().newInstance();
            EngineWorld.call(main(), "keep");
            assertTrue(PlugManAPI.registerStateKeeper(stranger, out -> {
            }));
            EnginePlugins.jar(plugins, "other");
            assertTrue(operation("load other").contains("ok=true"), console.toString());
            EngineWorld.eventually("dropped", () -> PlugManBridge.stateKeeper(loader).isEmpty());
            assertTrue(PlugManBridge.stateKeeper(loader()).isPresent(), "a plugin that is there keeps its own");
        }
    }

    private WeakReference<ClassLoader> oneLife() throws Exception {
        EngineWorld.call(main(), "keep");
        var reference = new WeakReference<>(loader());
        assertTrue(operation("reload target").contains("ok=true"), console.toString());
        return reference;
    }

    @Test
    void theLoaderOfAPluginThatUsedTheApiIsCollected() throws Exception {
        loadTarget();
        EngineProbe.at("target.init", main -> PlugManAPI.handedState(main));
        var first = oneLife();
        var second = oneLife();
        EngineProbe.reset();
        Thread.sleep(300);
        assertTrue(tasks.asMain(() -> {
        }, Duration.ofSeconds(5)));
        assertTrue(Collect.awaitCleared(Duration.ofSeconds(60), first, second));
        failures.removeIf(thrown -> thrown instanceof OutOfMemoryError);
    }

    @Test
    void withoutPlugManTheApiIsSilent() throws Exception {
        loadTarget();
        EngineWorld.call(main(), "keep");
        PlugManBridge.uninstall(link);
        assertFalse(PlugManAPI.isOperationRunning());
        assertEquals(Optional.empty(), PlugManAPI.handedState(main()));
        assertEquals(Optional.empty(), PlugManBridge.stateKeeper(loader()), "nothing is kept");
    }
}
