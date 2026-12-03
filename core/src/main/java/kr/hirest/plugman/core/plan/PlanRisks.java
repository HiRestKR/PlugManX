package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.plan.JarReview.Review;

import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static kr.hirest.plugman.core.model.MessageKey.*;
import static kr.hirest.plugman.core.model.Reason.of;

/**
 * The risk lines of one plan, in the order they were found, each once. Collects what the closure, the chosen jars, the
 * rollback facts and the whole bundle say. Off the main thread.
 */
final class PlanRisks {
    private static final int SHOWN = 3;

    private final JarReview.Services s;
    private final PlanRun.Snapshot snap;
    private final Op op;
    private final OpOptions o;
    private final Set<Reason> risks = new LinkedHashSet<>();

    PlanRisks(JarReview.Services services, PlanRun.Snapshot snapshot, Op op, OpOptions options) {
        this.s = services;
        this.snap = snapshot;
        this.op = op;
        this.o = options;
    }

    List<Reason> list() {
        return List.copyOf(risks);
    }

    /**
     * Risk lines that the linkage made itself.
     */
    void passThrough(Collection<Reason> reasons) {
        risks.addAll(reasons);
    }

    void closure(DependentsClosure.Result c) {
        c.leftRunning().forEach(id -> risks.add(of(RISK_LEFT_RUNNING, id.name())));
        c.undeclared().forEach(u -> risks.add(of(RISK_UNDECLARED, u.user().name(), u.target().name())));
        c.maybeLinked().forEach(u -> risks.add(of(RISK_MAYBE_LINKED, u.user().name(), u.target().name())));
        risks.addAll(c.risks());
    }

    /**
     * Users with package-level evidence only that keep running while {@code members} go (K17).
     */
    void maybeLinked(DependencyGraph running, Collection<PluginId> members) {
        for (var id : members) {
            for (var use : running.usersOf(id)) {
                if (!use.declared() && !use.exact() && !members.contains(use.user())) risks.add(of(RISK_MAYBE_LINKED, use.user().name(), id.name()));
            }
        }
    }

    /**
     * What one member's jar and its running instance say. {@code running} is the graph of the plugins as they run now.
     */
    void member(PluginId id, Review review, DependencyGraph running, Set<PluginId> bundle) {
        risks.addAll(review.applied().risks());
        if (review.file().isEmpty()) return;
        var file = review.file().get();
        var name = id.name();
        if (file.update()) risks.add(of(RISK_UPDATE_JAR, name, file.fileName()));
        var found = running.info(id);
        if (found.isEmpty() || op == Op.LOAD) return;
        var info = found.get();
        var stored = s.stored().running(id);
        if (stored.map(x -> x.sha256().equalsIgnoreCase(review.sha256())).orElse(false)) {
            risks.add(of(RISK_SAME_JAR, name));
        } else if (!file.update() && info.state() == PluginState.ENABLED && sameFile(file.path(), s.stored().origin(info))
            && (stored.isPresent() || file.modified() > s.platform().loadedAt(id).toEpochMilli())) {
            risks.add(of(RISK_JAR_OVERWRITTEN, name));
        }
        var reloads = op == Op.RELOAD || op == Op.RESTART;
        if (reloads && info.state() == PluginState.ENABLED) {
            s.stored().missing(id).ifPresent(why -> risks.add(of(RISK_NO_ROLLBACK, name, why)));
        }
        review.descriptor().ifPresent(d -> {
            if (!d.version().equals(info.version())) risks.add(of(RISK_DATA_MIGRATED, name));
            if (reloads && info.state() == PluginState.ENABLED) newDependencies(info, d, running, bundle);
        });
    }

    /**
     * Paper plugins that stay loaded use the dependency graph of the server start, by name: a dependency that the new
     * descriptor adds is invisible to them (02-leaf-paper-design, section 10).
     */
    private void newDependencies(PluginInfo info, JarDescriptor d, DependencyGraph running, Set<PluginId> bundle) {
        if (info.kind() != PluginKind.PAPER) return;
        var paperUserStays = running.usersOf(info.id()).stream().anyMatch(use -> !bundle.contains(use.user())
            && running.info(use.user()).map(user -> user.kind() == PluginKind.PAPER).orElse(false));
        if (!paperUserStays) return;
        var known = new HashSet<String>();
        for (var old : info.required()) known.add(old.name().toLowerCase(Locale.ROOT));
        for (var old : info.optional()) known.add(old.name().toLowerCase(Locale.ROOT));
        var added = new LinkedHashSet<PluginId>(d.required());
        added.addAll(d.optional());
        for (var dependency : added) {
            if (!known.contains(dependency.name().toLowerCase(Locale.ROOT))) {
                risks.add(of(RISK_NEW_DEPENDENCY, info.id().name(), dependency.name()));
            }
        }
    }

    /**
     * Plugins that stay while WorldGuard is loaded anew: their flags are gone.
     */
    void flagsLost(PluginId worldGuard, Collection<PluginId> left) {
        if (!left.isEmpty()) risks.add(of(RISK_WORLDGUARD_LEFT, worldGuard.name(), PlanReasons.names(left)));
    }

    /**
     * WorldGuard is loaded anew although nobody asked for it.
     */
    void worldGuardToo(List<PluginId> because, PluginId worldGuard) {
        var rest = because.size() - SHOWN;
        var shown = PlanReasons.names(rest > 0 ? because.subList(0, SHOWN) : because);
        Object names = rest > 0 ? of(RISK_WORLDGUARD_NAMES, shown, Integer.toString(rest)) : shown;
        risks.add(of(RISK_WORLDGUARD_TOGETHER, names, worldGuard.name()));
    }

    /**
     * A plugin whose flags WorldGuard will not take, loaded all the same.
     */
    void flagsClosed(PluginId id) {
        risks.add(of(RISK_WORLDGUARD_FLAGS, id.name()));
    }

    /**
     * What the bundle as a whole says: cycles, many library plugins, the data reload, the class loader list.
     *
     * @param effective the graph with the new descriptors, as the load order is made from
     */
    void bundle(DependencyGraph effective, List<PluginId> bundle, Map<PluginId, Review> reviews, List<PluginId> loadOrder) {
        effective.cycles(bundle).forEach(path -> risks.add(of(RISK_CYCLE, path.stream().map(PluginId::name).collect(Collectors.joining(" -> ")))));
        var libraries = bundle.stream().filter(id -> reviews.get(id).applied().findings().stream()
            .anyMatch(f -> f.feature() == Feature.LIBRARY_LOADER)).count();
        if (libraries > 2) risks.add(of(RISK_LIBRARY_BUNDLE, Long.toString(libraries)));
        if (o.data() && !loadOrder.isEmpty()) {
            risks.add(of(RISK_RAW_COMMANDS));
            risks.add(of(RISK_DATA_PLAYERS));
        }
        var paper = bundle.stream().anyMatch(id -> reviews.get(id).descriptor().map(JarDescriptor::kind)
            .or(() -> effective.info(id).map(PluginInfo::kind)).orElse(PluginKind.BUKKIT) == PluginKind.PAPER);
        if (paper) {
            snap.selfCheck().missingOptional().stream().filter(x -> x.toLowerCase(Locale.ROOT).contains("classloader"))
                .forEach(x -> risks.add(of(RISK_CLASS_LOADER_LIST, x)));
        }
    }

    private static boolean sameFile(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

}
