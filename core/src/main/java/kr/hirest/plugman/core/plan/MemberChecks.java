package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.plan.JarReview.Review;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static kr.hirest.plugman.core.model.MessageKey.REFUSED_MISSING_DEPENDENCY;
import static kr.hirest.plugman.core.model.MessageKey.REFUSED_NAME_TAKEN;
import static kr.hirest.plugman.core.model.Reason.of;
import static kr.hirest.plugman.core.plan.PlanReasons.names;

/**
 * Why one member of a bundle cannot be handled: its jar, its findings, a dependency that nobody provides, a name that
 * another plugin has. Dependencies and names are checked against the plugins that stay, plus the new descriptors of the
 * members that load (contract rule 3). Pure.
 */
final class MemberChecks {
    private static final Set<Op> LOADS = EnumSet.of(Op.RELOAD, Op.RESTART, Op.ENABLE, Op.LOAD);

    private final PlanRun.Snapshot snap;
    private final Op op;
    private final WorldGuardFlags flags;

    MemberChecks(PlanRun.Snapshot snap, Op op, WorldGuardFlags flags) {
        this.snap = snap;
        this.op = op;
        this.flags = flags;
    }

    /**
     * Whether the operation loads the members' jars.
     */
    static boolean loads(Op op) {
        return LOADS.contains(op);
    }

    /**
     * What the member's jar and findings say, whatever happens to the others.
     */
    Optional<Reason> own(PluginId id, Map<PluginId, Review> reviews) {
        var review = reviews.get(id);
        return review.refusal().or(() -> review.applied().refusal());
    }

    /**
     * Why the WorldGuard flags of {@code id} cannot be registered with this bundle.
     */
    Optional<Reason> flags(PluginId id, Set<PluginId> bundle, Map<PluginId, Review> reviews) {
        return flags.refusal(id, bundle, reviews.get(id));
    }

    /**
     * The first problem of {@code id}, if any. {@code bundle} is what goes down and, for operations that load, comes up again.
     */
    Optional<Reason> problem(PluginId id, Set<PluginId> bundle, DependencyGraph g, Map<PluginId, Review> reviews) {
        var own = own(id, reviews);
        if (own.isPresent()) return own;
        var closed = flags(id, bundle, reviews);
        if (closed.isPresent()) return closed;
        var descriptor = reviews.get(id).descriptor();
        if (!loads(op) || descriptor.isEmpty()) return Optional.empty();
        var d = descriptor.get();
        Set<PluginId> unloading = op == Op.LOAD ? Set.of() : bundle;
        var available = new HashSet<String>();
        for (var p : snap.plugins()) {
            if (p.state() == PluginState.ENABLED && !unloading.contains(p.id())) available.addAll(lower(p.id(), p.provides()));
        }
        for (var member : bundle) {
            available.addAll(reviews.get(member).descriptor().map(x -> lower(x.id(), x.provides()))
                .orElseGet(() -> g.info(member).map(i -> lower(i.id(), i.provides())).orElse(Set.of())));
        }
        var missing = d.required().stream().filter(r -> !available.contains(r.name().toLowerCase(Locale.ROOT))).toList();
        if (!missing.isEmpty()) return Optional.of(of(REFUSED_MISSING_DEPENDENCY, names(missing)));
        for (var p : snap.plugins()) {
            if (unloading.contains(p.id()) || p.id().equals(id)) continue;
            var clash = clash(d, p.id(), p.provides());
            if (clash.isPresent()) return clash;
        }
        for (var member : bundle) {
            var other = reviews.get(member).descriptor();
            if (member.equals(id) || other.isEmpty()) continue;
            var clash = clash(d, other.get().id(), other.get().provides());
            if (clash.isPresent()) return clash;
        }
        return Optional.empty();
    }

    private static Set<String> lower(PluginId id, Set<String> provides) {
        var names = new HashSet<String>();
        names.add(id.name().toLowerCase(Locale.ROOT));
        provides.forEach(p -> names.add(p.toLowerCase(Locale.ROOT)));
        return names;
    }

    private static Optional<Reason> clash(JarDescriptor d, PluginId otherId, Set<String> otherProvides) {
        var own = d.id().name();
        if (d.id().equals(otherId)) return Optional.of(of(REFUSED_NAME_TAKEN, own, otherId.name()));
        for (var provided : d.provides()) {
            if (provided.equalsIgnoreCase(otherId.name())) return Optional.of(of(REFUSED_NAME_TAKEN, provided, otherId.name()));
        }
        if (otherProvides.stream().anyMatch(own::equalsIgnoreCase)) return Optional.of(of(REFUSED_NAME_TAKEN, own, otherId.name()));
        return Optional.empty();
    }
}
