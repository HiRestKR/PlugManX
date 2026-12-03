package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.Scope;
import kr.hirest.plugman.core.platform.StepRecorder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * A recorder for engine tests. Scopes must be closed in the reverse order, each once.
 */
public final class RecordedSteps implements StepRecorder {
    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());
    private final List<CleanCount> cleaned = Collections.synchronizedList(new ArrayList<>());
    private final Deque<Object> open = new ArrayDeque<>();

    /**
     * Lines such as {@code CLEAN A}, {@code DISABLE A code}, {@code DISABLE A wait}, {@code PREPARE A async}.
     */
    public List<String> lines() {
        return List.copyOf(lines);
    }

    public List<CleanCount> cleaned() {
        return List.copyOf(cleaned);
    }

    public boolean balanced() {
        return open.isEmpty();
    }

    @Override
    public Scope enter(Step s, PluginId id) {
        return open(s + " " + Objects.requireNonNull(id));
    }

    @Override
    public Scope pluginCode(Step s, PluginId id) {
        return open(s + " " + Objects.requireNonNull(id) + " code");
    }

    @Override
    public Scope waiting(Step s, PluginId id) {
        return open(s + " " + Objects.requireNonNull(id) + " wait");
    }

    @Override
    public void async(Step s, PluginId id, long nanos) {
        lines.add(s + " " + Objects.requireNonNull(id) + " async");
    }

    @Override
    public void clean(String what, int n) {
        cleaned.add(new CleanCount(what, n));
    }

    private Scope open(String line) {
        lines.add(line);
        var token = new Object();
        open.push(token);
        return () -> {
            if (open.peek() != token) throw new AssertionError("scope closed twice or out of order: " + line);
            open.pop();
        };
    }
}
