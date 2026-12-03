package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.plan.JarReview.Review;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Plugins that register WorldGuard flags in onLoad (K31). WorldGuard closes its registry when it is enabled, so such a
 * plugin comes up only when both are in one bundle, or when WorldGuard does not run. One plan's, off the main thread.
 */
final class WorldGuardFlags {
    static final PluginId WORLD_GUARD = new PluginId("WorldGuard");

    private final DependencyGraph graph;
    private final Op op;
    private final boolean all;
    private final OpOptions o;
    private final PluginId worldGuard;

    /**
     * @param graph the plugins as they run now
     */
    WorldGuardFlags(DependencyGraph graph, Op op, boolean all, OpOptions options) {
        this.graph = graph;
        this.op = op;
        this.all = all;
        this.o = options;
        worldGuard = resolve(graph);
    }

    /**
     * The plugin with the name or else one that provides it; one that runs comes first.
     */
    private static PluginId resolve(DependencyGraph graph) {
        for (var enabled : List.of(true, false)) {
            var fitting = graph.plugins().stream().filter(info -> (info.state() == PluginState.ENABLED) == enabled).toList();
            for (var info : fitting) if (info.id().equals(WORLD_GUARD)) return info.id();
            for (var info : fitting) if (info.provides().stream().anyMatch(WORLD_GUARD.name()::equalsIgnoreCase)) return info.id();
        }
        return WORLD_GUARD;
    }

    /**
     * The plugin that is WorldGuard here.
     */
    PluginId worldGuard() {
        return worldGuard;
    }

    /**
     * The running members for whose flags WorldGuard must join the reload (D8); empty when nothing must, or cannot: with
     * {@code --force}, when nobody joins anybody, and when WorldGuard is protected.
     */
    List<PluginId> needWorldGuard(List<PluginId> members, Map<PluginId, Review> reviews) {
        if (!reloads() || o.dependents() == DependentsMode.OFF || isProtected()) return List.of();
        var bundle = new LinkedHashSet<>(members);
        return members.stream().filter(id -> running(id) && refused(bundle, reviews.get(id))).toList();
    }

    static boolean found(Review review) {
        return certain(review) || has(review, Feature.WORLDGUARD_FLAGS_POSSIBLE);
    }

    private static boolean certain(Review review) {
        return has(review, Feature.WORLDGUARD_FLAGS);
    }

    private static boolean has(Review review, Feature feature) {
        return review.applied().findings().stream().anyMatch(finding -> finding.feature() == feature);
    }

    /**
     * Why a member that loads would find the registry closed; never with {@code --force}.
     */
    Optional<Reason> refusal(PluginId id, Set<PluginId> bundle, Review review) {
        return refused(bundle, review) ? Optional.of(reason(id)) : Optional.empty();
    }

    boolean refused(Set<PluginId> bundle, Review review) {
        return !o.force() && certain(review) && closed(bundle);
    }

    /**
     * Whether the member is loaded although the registry is closed.
     */
    boolean risky(Set<PluginId> bundle, Review review) {
        return found(review) && closed(bundle) && !refused(bundle, review);
    }

    /**
     * Whether the finding means nothing for this bundle.
     */
    boolean settled(FeatureFinding finding, Set<PluginId> bundle) {
        var flags = finding.feature() == Feature.WORLDGUARD_FLAGS || finding.feature() == Feature.WORLDGUARD_FLAGS_POSSIBLE;
        return flags && !closed(bundle);
    }

    /**
     * WorldGuard and the members that register flags with it; they must not be cut apart.
     */
    Set<PluginId> together(Set<PluginId> bundle, Map<PluginId, Review> reviews) {
        if (!MemberChecks.loads(op) || !bundle.contains(worldGuard)) return Set.of();
        var out = new LinkedHashSet<PluginId>();
        for (var id : bundle) if (id.equals(worldGuard) || found(reviews.get(id))) out.add(id);
        return out;
    }

    /**
     * Who uses a WorldGuard that is loaded anew, and stays.
     *
     * @param running the plugins as they run now, with the link reports
     */
    List<PluginInfo> leftRunning(DependencyGraph running, Collection<PluginId> bundle) {
        if (!loadsWorldGuardAnew(bundle)) return List.of();
        return running.usersOf(worldGuard).stream().map(DependencyGraph.Use::user).filter(id -> !bundle.contains(id))
            .flatMap(id -> running.info(id).stream()).toList();
    }

    private boolean loadsWorldGuardAnew(Collection<PluginId> bundle) {
        return reloads() && bundle.contains(worldGuard);
    }

    private boolean closed(Set<PluginId> bundle) {
        return MemberChecks.loads(op) && running(worldGuard) && !loadsWorldGuardAnew(bundle);
    }

    private boolean reloads() {
        return op == Op.RELOAD || op == Op.RESTART;
    }

    private boolean running(PluginId id) {
        return graph.info(id).map(info -> info.state() == PluginState.ENABLED).orElse(false);
    }

    private boolean isProtected() {
        return graph.info(worldGuard).map(PluginInfo::isProtected).orElse(false);
    }

    private Reason reason(PluginId id) {
        var key = isProtected() ? MessageKey.REFUSED_WORLDGUARD_PROTECTED
            : !all && reloads() && running(id) ? MessageKey.REFUSED_WORLDGUARD_RELOAD : MessageKey.REFUSED_WORLDGUARD_RESTART;
        return Reason.of(key, id.name());
    }
}
