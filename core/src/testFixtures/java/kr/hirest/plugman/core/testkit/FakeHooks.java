package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.platform.Hooks;
import kr.hirest.plugman.core.state.StateVault;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Hooks as the test sets them. All must be called on the main thread.
 */
public final class FakeHooks implements Hooks {
    private final FakeTasks tasks;
    private final CallLog log;
    private final FakeEngine engine;
    private final Map<PluginId, Reason> refusals = new HashMap<>();
    private final Map<PluginId, Consumer<StateVault.Writer>> keepers = new HashMap<>();
    private final List<Result> results = new ArrayList<>();
    private RuntimeException beforeFailure;
    private RuntimeException afterFailure;

    FakeHooks(FakeTasks tasks, CallLog log, FakeEngine engine) {
        this.tasks = tasks;
        this.log = log;
        this.engine = engine;
    }

    /**
     * The plugin does not want to be unloaded.
     */
    public FakeHooks refuse(String plugin, Reason reason) {
        refusals.put(new PluginId(plugin), reason);
        return this;
    }

    /**
     * What the plugin saves before its reload. It may throw.
     */
    public FakeHooks keeper(String plugin, Consumer<StateVault.Writer> keeper) {
        keepers.put(new PluginId(plugin), keeper);
        return this;
    }

    public FakeHooks failBefore(RuntimeException failure) {
        beforeFailure = failure;
        return this;
    }

    public FakeHooks failAfter(RuntimeException failure) {
        afterFailure = failure;
        return this;
    }

    /**
     * Every result that {@link #after} was given.
     */
    public List<Result> results() {
        return List.copyOf(results);
    }

    @Override
    public Optional<Reason> askUnload(PluginId id) {
        tasks.requireMain("hooks.askUnload");
        log.add("ask " + id);
        engine.askHook(id);
        return Optional.ofNullable(refusals.get(id));
    }

    @Override
    public void before(Op op, List<PluginId> ids, OpOptions o) {
        tasks.requireMain("hooks.before");
        log.add("before " + op + " " + ids);
        engine.beforeHook();
        if (beforeFailure != null) throw beforeFailure;
    }

    @Override
    public void collectState(PluginId id, StateVault.Writer w) {
        tasks.requireMain("hooks.collectState");
        log.add("state " + id);
        engine.stateHook(id);
        var keeper = keepers.get(id);
        if (keeper != null) keeper.accept(w);
    }

    @Override
    public void after(Result r) {
        tasks.requireMain("hooks.after");
        log.add("after " + r.op() + " " + r.success());
        engine.afterHook();
        results.add(r);
        if (afterFailure != null) throw afterFailure;
    }
}
