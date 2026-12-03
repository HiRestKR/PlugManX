package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Holder;
import kr.hirest.plugman.core.platform.LeakProbe;
import kr.hirest.plugman.core.platform.UnloadTicket;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Finds the holders that the test sets.
 */
public final class FakeLeakProbe implements LeakProbe {
    private final FakeTasks tasks;
    private final CallLog log;
    private final Map<PluginId, List<Holder>> cheap = new HashMap<>();
    private final Map<PluginId, List<Holder>> deep = new HashMap<>();

    FakeLeakProbe(FakeTasks tasks, CallLog log) {
        this.tasks = tasks;
        this.log = log;
    }

    public FakeLeakProbe cheap(String plugin, Holder... holders) {
        cheap.put(new PluginId(plugin), List.of(holders));
        return this;
    }

    public FakeLeakProbe deep(String plugin, Holder... holders) {
        deep.put(new PluginId(plugin), List.of(holders));
        return this;
    }

    @Override
    public List<Holder> cheap(UnloadTicket t) {
        tasks.requireMain("leakProbe.cheap");
        log.add("cheap " + t.id());
        return cheap.getOrDefault(t.id(), List.of());
    }

    @Override
    public CompletableFuture<List<Holder>> deep(UnloadTicket t, Duration limit) {
        tasks.requireOffMain("leakProbe.deep");
        log.add("deep " + t.id() + " " + limit);
        var future = new CompletableFuture<List<Holder>>();
        tasks.async(() -> future.complete(deep.getOrDefault(t.id(), List.of())));
        return future;
    }
}
