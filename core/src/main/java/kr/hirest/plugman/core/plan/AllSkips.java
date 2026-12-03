package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.plan.JarReview.Review;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static kr.hirest.plugman.core.model.MessageKey.*;
import static kr.hirest.plugman.core.model.Reason.of;

/**
 * Decides what {@code all} leaves out. First the plugins whose own jar is no good; then, until nothing changes, the plugins
 * with a hard user that is left out, and the plugins whose dependency or name check fails against what is really going to be
 * there. A round only takes plugins away, so it ends. Off the main thread.
 */
final class AllSkips {
    private final MemberChecks checks;
    private final DependencyGraph graph;
    private final Map<PluginId, Review> reviews;
    private final List<Skip> skipped;

    /**
     * @param skipped gets one entry for every plugin that is left out; it may hold some already
     */
    AllSkips(MemberChecks checks, DependencyGraph graph, Map<PluginId, Review> reviews, List<Skip> skipped) {
        this.checks = checks;
        this.graph = graph;
        this.reviews = reviews;
        this.skipped = skipped;
    }

    List<PluginId> settle(Collection<PluginId> candidates) {
        var out = new LinkedHashSet<PluginId>(skipped.stream().map(Skip::id).toList());
        var left = new LinkedHashSet<>(candidates);
        for (var id : candidates) checks.own(id, reviews).ifPresent(problem -> skip(id, toSkip(problem), left, out));
        do {
            followUsers(left, out);
        } while (checkAgain(left, out));
        return List.copyOf(left);
    }

    private void followUsers(Set<PluginId> left, Set<PluginId> out) {
        for (var changed = true; changed; ) {
            changed = false;
            for (var id : List.copyOf(left)) {
                if (graph.usersOf(id).stream().noneMatch(use -> use.hard() && out.contains(use.user()))) continue;
                skip(id, checks.flags(id, left, reviews).map(AllSkips::toSkip).orElse(of(SKIP_DEPENDENT_SKIPPED)), left, out);
                changed = true;
            }
        }
    }

    private boolean checkAgain(Set<PluginId> left, Set<PluginId> out) {
        var bundle = new LinkedHashSet<>(left);
        for (var id : bundle) checks.problem(id, bundle, graph, reviews).ifPresent(problem -> skip(id, toSkip(problem), left, out));
        return left.size() < bundle.size();
    }

    private void skip(PluginId id, Reason why, Set<PluginId> left, Set<PluginId> out) {
        skipped.add(new Skip(id, why));
        left.remove(id);
        out.add(id);
    }

    private static Reason toSkip(Reason refusal) {
        return switch (refusal.key()) {
            case REFUSED_REGISTRY, REFUSED_RESTART_NEEDED -> of(SKIP_RESTART_NEEDED);
            case REFUSED_FORCE_ONLY, REFUSED_WORLD_GENERATOR -> of(SKIP_FORCE_NEEDED);
            default -> of(SKIP_REFUSED, refusal);
        };
    }
}
