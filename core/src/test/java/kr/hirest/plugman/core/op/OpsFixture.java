package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.config.ConfigValues;
import kr.hirest.plugman.core.config.Messages;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.state.StateVault;
import kr.hirest.plugman.core.store.JarStore;
import kr.hirest.plugman.core.testkit.FakeEngine;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import kr.hirest.plugman.core.testkit.FakeTasks;

import java.nio.file.Path;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A fake server with a real jar store, the real planner fingerprint and every collaborator of {@link Operations}
 * recorded.
 */
final class OpsFixture {
    /**
     * State session that remembers what it was told.
     */
    static final class RecordingState implements StateSession {
        final List<String> calls = new CopyOnWriteArrayList<>();
        Consumer<String> onClose = id -> {
        };
        volatile Runnable onOpen = () -> {
        };
        volatile Throwable failOpen;

        @Override
        public void open(String opId, Map<PluginId, String> membersWithRunningVersion) {
            onOpen.run();
            if (failOpen != null) sneaky(failOpen);
            calls.add("open " + membersWithRunningVersion);
        }

        @Override
        public StateVault.Writer writer(PluginId id) {
            return (key, value) -> calls.add("put " + id + " " + key);
        }

        @Override
        public void seal() {
            calls.add("seal");
        }

        @Override
        public void rolledBack(PluginId id) {
            calls.add("rolledBack " + id);
        }

        @Override
        public void drop(PluginId id) {
            calls.add("drop " + id);
        }

        @Override
        public List<Reason> close(String opId) {
            calls.add("close");
            onClose.accept(opId);
            return List.of();
        }

        @Override
        public void discard() {
            calls.add("discard");
        }
    }

    static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);
    static final OpOptions WITH_DATA = new OpOptions(true, false, DependentsMode.LINKED);

    final FakePlatform platform;
    final FakeTasks tasks;
    final FakeEngine engine;
    final JarStore store;
    final Messages messages;
    final Operations ops;
    final RecordingState state = new RecordingState();
    final List<String> lines = new CopyOnWriteArrayList<>();
    final List<Reason> console = new CopyOnWriteArrayList<>();
    final List<UnloadTicket> tracked = new CopyOnWriteArrayList<>();
    final List<Result> reports = new CopyOnWriteArrayList<>();
    final kr.hirest.plugman.core.testkit.FakeConfigState config = new kr.hirest.plugman.core.testkit.FakeConfigState();
    final kr.hirest.plugman.core.plan.Planner planner;
    volatile ConfigValues.JarStore limits = new ConfigValues.JarStore(100, 10, 2);
    volatile Runnable onLimits = () -> {
    };
    volatile java.time.Duration hookCost = java.time.Duration.ZERO;
    volatile java.time.Duration fingerprintCost = java.time.Duration.ZERO;
    volatile Throwable leakFailure;
    volatile boolean instantBoom;
    final java.util.concurrent.atomic.AtomicBoolean nanosBoom = new java.util.concurrent.atomic.AtomicBoolean();
    volatile Throwable reportFailure;
    volatile Throwable consoleFailure;
    volatile Consumer<String> onHook = name -> {
    };
    volatile java.util.function.Function<PluginId, java.util.Set<PluginId>> users = id -> java.util.Set.of();
    volatile java.util.function.Function<Plan, List<Plan>> split = plan -> List.of(plan);

    OpsFixture(Path root, FakePlugin... running) {
        this(root, false, Map.of(), running);
    }

    /**
     *  engineOverrides replaces engine methods by name; the function gets the arguments and may return null or throw
     */
    OpsFixture(Path root, boolean velocity, Map<String, java.util.function.Function<Object[], Object>> engineOverrides, FakePlugin... running) {
        platform = (velocity ? FakePlatform.velocity(root) : FakePlatform.server(root)).running(running);
        tasks = platform.tasks();
        engine = platform.engine();
        messages = new Messages(platform.dataDirectory(), InstantSource.system(), reason -> {
        });
        store = new JarStore(platform.dataDirectory(), messages, () -> {
            onLimits.run();
            return limits;
        }, InstantSource.system(), console::add);
        store.start();
        planner = new kr.hirest.plugman.core.plan.Planner(platform, new kr.hirest.plugman.core.plan.PluginFiles(platform),
            new kr.hirest.plugman.core.store.StoreFacts(store), config);
        var env = new OperationEnv(view(engineOverrides), store, messages, state, unload -> {
                if (leakFailure != null) sneaky(leakFailure);
                tracked.add(unload);
            }, (plan, result) -> {
                if (reportFailure != null) sneaky(reportFailure);
                reports.add(result);
            },
            new kr.hirest.plugman.core.plan.FingerprintNow() {
                @Override
                public String apply(Plan plan, Map<PluginId, Path> jars) {
                    platform.clock().advance(fingerprintCost);
                    return planner.fingerprintNow(plan, jars);
                }

                @Override
                public java.util.Set<PluginId> users(Plan plan, PluginId id) {
                    return users.apply(id);
                }

                @Override
                public List<String> all(List<Plan> plans, Map<PluginId, Path> jars) {
                    return planner.measuring().all(plans, jars);
                }
            }, plan -> split.apply(plan),
            lines::add, reason -> {
                if (consoleFailure != null) sneaky(consoleFailure);
                console.add(reason);
            }, () -> {
                if (instantBoom) throw new IllegalStateException("clock");
                return platform.clock().instant();
            }, this::nanos);
        ops = new Operations(env);
    }

    /**
     * A plan over these plugins in load order (needed first). Unload order is the reverse. The chosen jar of every
     * member is the file in plugins/, unless {@code jars} says otherwise.
     */
    Plan plan(Op op, OpOptions options, String... names) {
        return plan(op, options, false, Map.of(), names);
    }

    Plan plan(Op op, OpOptions options, boolean all, Map<PluginId, Path> jars, String... names) {
        var load = new ArrayList<PluginId>();
        for (var name : names) load.add(new PluginId(name));
        var unload = new ArrayList<>(load).reversed();
        var chosen = new LinkedHashMap<PluginId, Path>();
        for (var id : load) chosen.put(id, jars.getOrDefault(id, platform.pluginsDirectory().resolve(id.name() + ".jar")));
        var loading = op == Op.UNLOAD || op == Op.DISABLE ? List.<PluginId>of() : load;
        var unloading = op == Op.LOAD ? List.<PluginId>of() : unload;
        return stamped(new Plan(op, all ? List.of() : List.copyOf(load), all, options, unloading, loading, loading.isEmpty() ? Map.of() : chosen, List.of(), List.of(), List.of(),
            Optional.empty(), ""));
    }

    /**
     * The plan with the fingerprint of the server as it is now, as the planner would have made it.
     */
    Plan stamped(Plan p) {
        try {
            var fingerprint = tasks.asMain(() -> planner.fingerprintNow(p, p.jars()));
            return new Plan(p.op(), p.targets(), p.all(), p.options(), p.unloadOrder(), p.loadOrder(), p.jars(), p.findings(), p.skipped(),
                p.risks(), p.refusal(), fingerprint);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The same plan asked for these plugins only; the others are dependents that come along.
     */
    Plan targets(Plan p, String... names) {
        return stamped(new Plan(p.op(), java.util.Arrays.stream(names).map(PluginId::new).toList(), p.all(), p.options(), p.unloadOrder(),
            p.loadOrder(), p.jars(), p.findings(), p.skipped(), p.risks(), p.refusal(), ""));
    }

    /**
     * Runs async tasks and ticks until the condition holds.
     */
    void until(java.util.function.BooleanSupplier condition) {
        for (var round = 0; round < 500; round++) {
            tasks.runAsync();
            if (condition.getAsBoolean()) return;
            tasks.tick();
        }
        throw new AssertionError("the condition never held");
    }

    /**
     * The store lets go of its folder; every test ends with it.
     */
    void close() {
        store.close();
    }

    /**
     * Runs everything until nothing is queued and returns the result.
     */
    <T> T finish(java.util.concurrent.CompletableFuture<T> future) throws Exception {
        tasks.runUntilIdle();
        return future.get(60, java.util.concurrent.TimeUnit.SECONDS);
    }

    Result run(Plan plan) throws Exception {
        return finish(ops.run(plan));
    }

    /**
     * Records the stamp and stores the running jar of a plugin, as the platform and TRACK would have done.
     */
    void capture(String name) throws Exception {
        var info = tasks.callMain(() -> platform.plugin(new PluginId(name)).orElseThrow());
        store.recordEnabled(info.id(), info.jar());
        if (store.captureRunning(info).stored().isEmpty()) throw new AssertionError("not captured: " + name);
    }

    private long nanos() {
        if (nanosBoom.compareAndSet(true, false)) throw new IllegalStateException("clock");
        return platform.clock().nanos();
    }

    private kr.hirest.plugman.core.platform.Platform view(Map<String, java.util.function.Function<Object[], Object>> overrides) {
        var engineView = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{kr.hirest.plugman.core.platform.Engine.class},
            (proxy, method, args) -> overrides.containsKey(method.getName()) ? overrides.get(method.getName()).apply(args) : call(engine, method, args));
        var hooksView = java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{kr.hirest.plugman.core.platform.Hooks.class},
            (proxy, method, args) -> {
                platform.clock().advance(hookCost);
                onHook.accept(method.getName());
                return call(platform.hooks(), method, args);
            });
        return (kr.hirest.plugman.core.platform.Platform) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{kr.hirest.plugman.core.platform.Platform.class},
            (proxy, method, args) -> method.getName().equals("engine") ? engineView
                : method.getName().equals("hooks") ? hooksView : call(platform, method, args));
    }

    private static Object call(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneaky(Throwable t) throws T {
        throw (T) t;
    }
}
