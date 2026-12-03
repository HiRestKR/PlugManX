package kr.hirest.plugman.core.testkit;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Links between plugins as the test sets them. Answers in the next async round.
 */
public final class FakeLinkage implements Linkage {
    private final FakeTasks tasks;
    private final CallLog log;
    private final Map<PluginId, Map<PluginId, Link>> users = new LinkedHashMap<>();
    private final Map<PluginId, List<Reason>> risks = new LinkedHashMap<>();

    FakeLinkage(FakeTasks tasks, CallLog log) {
        this.tasks = tasks;
        this.log = log;
    }

    /**
     * Makes {@code user} use classes of {@code target}.
     */
    public FakeLinkage link(String user, String target, String evidence, boolean exact) {
        users.computeIfAbsent(new PluginId(target), key -> new LinkedHashMap<>()).put(new PluginId(user), new Link(evidence, exact));
        return this;
    }

    public FakeLinkage risk(String target, Reason risk) {
        risks.computeIfAbsent(new PluginId(target), key -> new ArrayList<>()).add(risk);
        return this;
    }

    @Override
    public CompletableFuture<LinkReport> users(PluginInfo target, Path runningJar, Collection<PluginInfo> candidates) {
        log.add("users " + target.id());
        var names = candidates.stream().map(PluginInfo::id).toList();
        var future = new CompletableFuture<LinkReport>();
        tasks.async(() -> {
            var found = new LinkedHashMap<>(users.getOrDefault(target.id(), Map.of()));
            found.keySet().retainAll(names);
            future.complete(new LinkReport(found, risks.getOrDefault(target.id(), List.of())));
        });
        return future;
    }
}
