package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads the jars that {@link FakePlugin} writes. Must be called off the main thread. For UNLOAD and DISABLE of a running
 * plugin it adds the findings of the live server that the test sets, and needs no readable jar (K24).
 */
public final class FakeInspector implements JarInspector {
    private final FakeTasks tasks;
    private final CallLog log;
    private final Map<PluginId, List<FeatureFinding>> live = new HashMap<>();

    FakeInspector(FakeTasks tasks, CallLog log) {
        this.tasks = tasks;
        this.log = log;
    }

    /**
     * What the live server says about a running plugin.
     */
    public FakeInspector live(String plugin, Feature feature, Support support, String evidence) {
        var id = new PluginId(plugin);
        live.computeIfAbsent(id, key -> new ArrayList<>()).add(new FeatureFinding(id, feature, support, evidence));
        return this;
    }

    @Override
    public JarDescriptor descriptor(Path jar) throws IOException {
        tasks.requireOffMain("inspector.descriptor");
        log.add("descriptor " + jar.getFileName());
        return FakePlugin.read(jar).descriptor();
    }

    @Override
    public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
        tasks.requireOffMain("inspector.inspect");
        log.add("inspect " + jar.getFileName() + " " + op);
        if (running.isEmpty() || (op != Op.UNLOAD && op != Op.DISABLE)) return FakePlugin.read(jar).findings();
        var found = new ArrayList<>(staticFindings(jar));
        found.addAll(live.getOrDefault(running.get().id(), List.of()));
        return List.copyOf(found);
    }

    private static List<FeatureFinding> staticFindings(Path jar) {
        try {
            return FakePlugin.read(jar).findings();
        } catch (IOException e) {
            return List.of();
        }
    }
}
