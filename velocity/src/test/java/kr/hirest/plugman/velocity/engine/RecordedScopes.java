package kr.hirest.plugman.velocity.engine;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Records the scopes of an operation as lines and checks that they are nested and used on one thread. */
class RecordedScopes implements StepRecorder {
    final List<String> lines = new ArrayList<>();
    final Map<String, Integer> cleaned = new TreeMap<>();
    private final List<String> open = new ArrayList<>();
    private Thread thread;

    @Override
    public Scope enter(Step s, PluginId id) {
        return scope(s + " " + id.name());
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        if (open.isEmpty()) throw new AssertionError("plugin code outside a scope");
        return scope("code " + s + " " + id.name());
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        if (open.isEmpty()) throw new AssertionError("a wait outside a scope");
        return scope("wait " + s + " " + id.name());
    }

    /** The lines without the waits. */
    List<String> withoutWaits() {
        return lines.stream().filter(line -> !line.startsWith("wait ")).toList();
    }

    @Override
    public synchronized void async(Step s, PluginId id, long nanos) {
        lines.add("async " + s + " " + id.name());
    }

    @Override
    public void clean(String what, int n) {
        cleaned.merge(what, n, Integer::sum);
    }

    List<String> stillOpen() {
        return open;
    }

    private Scope scope(String line) {
        if (thread == null) thread = Thread.currentThread();
        if (thread != Thread.currentThread()) throw new AssertionError("a scope on another thread");
        lines.add(line);
        open.add(line);
        return () -> {
            if (!open.removeLast().equals(line)) throw new AssertionError("scopes are not nested");
        };
    }
}
