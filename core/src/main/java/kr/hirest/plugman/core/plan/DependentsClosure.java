package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.util.Copies;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * The plugins that are reloaded or unloaded together with some targets: the closure over {@link DependencyGraph#joins}.
 * The link report of every member is fetched through {@link Linkage#users}, one hop after the other, each member once per
 * computation. Nothing is kept between computations: a report depends on which classes are loaded right now, so only
 * the linkage may cache the bytecode scan behind it. Nothing here blocks: each round is a {@code thenCompose}.
 *
 * <p>Link reports are fetched for every member in every mode, because what stays running is found from them: also OFF
 * and REQUIRED_ONLY need them to say who keeps using old classes.
 */
final class DependentsClosure {
    /**
     * Why a plugin joined: the way it uses {@code target}, which is a target or a member that joined earlier.
     */
    record Joined(DependencyGraph.Use use, PluginId target) {
    }

    record UserOf(PluginId user, PluginId target) {
    }

    /**
     * @param members           the targets, then the plugins that joined, hop by hop in server order
     * @param protectedBlocking protected plugins that need a member, or provably use it: the operation cannot go on
     * @param protectedSkipped  protected plugins that only declare a soft dependency: they stay, nothing follows them
     * @param undeclared        joined because their link is exact, without any declaration
     * @param maybeLinked       undeclared users with package-level evidence only: not joined
     * @param leftRunning       required or linked users of a member that are not members, so they keep old classes
     * @param risks             the risk lines of the link reports, as the linkage made them
     * @param links             every report that was fetched: target, then user
     */
    record Result(List<PluginId> members, Map<PluginId, Joined> joined, List<PluginId> protectedBlocking,
                  List<PluginId> protectedSkipped, List<UserOf> undeclared, List<UserOf> maybeLinked,
                  List<PluginId> leftRunning, List<Reason> risks, Map<PluginId, Map<PluginId, Link>> links) {
    }

    private record Walk(Set<PluginId> members, Map<PluginId, Joined> joined, Set<PluginId> blocking, Set<PluginId> skipped) {
    }

    private final Linkage linkage;

    DependentsClosure(Linkage linkage) {
        this.linkage = linkage;
    }

    CompletableFuture<Result> compute(DependencyGraph base, Collection<PluginId> targets, DependentsMode mode) {
        return round(base, targets.stream().filter(id -> base.index(id) >= 0).distinct().toList(), mode, new LinkedHashMap<>());
    }

    private CompletableFuture<Result> round(DependencyGraph base, List<PluginId> targets, DependentsMode mode,
                                            Map<PluginId, LinkReport> known) {
        var graph = base.withLinks(linksOf(known));
        var walk = walk(graph, targets, mode);
        var missing = walk.members().stream().filter(id -> running(graph, id) && !known.containsKey(id)).toList();
        if (missing.isEmpty()) return CompletableFuture.completedFuture(result(graph, walk, known));
        var candidates = graph.plugins().stream().filter(p -> p.state() == PluginState.ENABLED).toList();
        var fetches = new ArrayList<CompletableFuture<LinkReport>>();
        for (var id : missing) fetches.add(fetch(graph.info(id).orElseThrow(), candidates));
        return CompletableFuture.allOf(fetches.toArray(CompletableFuture[]::new)).thenCompose(done -> {
            for (var i = 0; i < missing.size(); i++) known.put(missing.get(i), fetches.get(i).getNow(null));
            return round(base, targets, mode, known);
        });
    }

    private CompletableFuture<LinkReport> fetch(PluginInfo target, List<PluginInfo> enabled) {
        var candidates = enabled.stream().filter(p -> !p.id().equals(target.id())).toList();
        try {
            return Objects.requireNonNull(linkage.users(target, target.jar(), candidates), "the linkage gave no future");
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static Walk walk(DependencyGraph graph, List<PluginId> targets, DependentsMode mode) {
        var members = new LinkedHashSet<>(targets);
        var joined = new LinkedHashMap<PluginId, Joined>();
        var blocking = new LinkedHashSet<PluginId>();
        var skipped = new LinkedHashSet<PluginId>();
        Deque<PluginId> queue = new ArrayDeque<>(members);
        while (!queue.isEmpty()) {
            var at = queue.poll();
            if (!running(graph, at)) continue;
            for (var use : graph.usersOf(at)) {
                var user = use.user();
                if (members.contains(user) || !DependencyGraph.joins(use, mode)) continue;
                if (graph.info(user).orElseThrow().isProtected()) {
                    if (use.hard()) {
                        blocking.add(user);
                        skipped.remove(user);
                    } else if (!blocking.contains(user)) {
                        skipped.add(user);
                    }
                    continue;
                }
                members.add(user);
                joined.put(user, new Joined(use, at));
                queue.add(user);
            }
        }
        return new Walk(members, joined, blocking, skipped);
    }

    private static Result result(DependencyGraph graph, Walk walk, Map<PluginId, LinkReport> known) {
        var undeclared = new ArrayList<UserOf>();
        walk.joined().forEach((user, why) -> {
            if (!why.use().declared() && why.use().exact()) undeclared.add(new UserOf(user, why.target()));
        });
        var maybe = new LinkedHashSet<UserOf>();
        var left = new LinkedHashSet<PluginId>();
        for (var member : walk.members()) {
            for (var use : graph.usersOf(member)) {
                var user = use.user();
                if (walk.members().contains(user)) continue;
                if (!use.declared() && use.linked() && !use.exact()) maybe.add(new UserOf(user, member));
                else if (!walk.blocking().contains(user) && (use.required() || use.linked())) left.add(user);
            }
        }
        var risks = new LinkedHashSet<Reason>();
        known.values().forEach(report -> risks.addAll(report.risks()));
        return new Result(List.copyOf(walk.members()), Copies.map(walk.joined(), "joined"), List.copyOf(walk.blocking()),
            List.copyOf(walk.skipped()), List.copyOf(undeclared), List.copyOf(maybe), List.copyOf(left),
            List.copyOf(risks), linksOf(known));
    }

    private static boolean running(DependencyGraph graph, PluginId id) {
        return graph.info(id).map(info -> info.state() == PluginState.ENABLED).orElse(false);
    }

    private static Map<PluginId, Map<PluginId, Link>> linksOf(Map<PluginId, LinkReport> known) {
        var links = new LinkedHashMap<PluginId, Map<PluginId, Link>>();
        known.forEach((target, report) -> links.put(target, report.users()));
        return links;
    }
}
