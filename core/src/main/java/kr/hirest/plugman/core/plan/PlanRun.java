package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.config.ConfigSnapshot;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.plan.JarReview.Review;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static kr.hirest.plugman.core.model.MessageKey.*;
import static kr.hirest.plugman.core.model.Reason.of;
import static kr.hirest.plugman.core.plan.PlanReasons.names;

/**
 * One planning run over one snapshot of the plugin list. Everything here runs off the main thread. Single targets turn a
 * problem into the plan's refusal; {@code all} turns it into a skip ({@link AllSkips}).
 *
 * <p>RELOAD and RESTART of a plugin that is disabled are planned like ENABLE: the dead entry goes (an empty unload) and the
 * jar is loaded. Asking the plugin whether it may go down and saving its state are the business of the operation, not of
 * the plan. A failing linkage or inspector makes the plan a refusal with error.internal (K19), never a failed future.
 *
 * <p>The unload order is made from the plugins as they run now (declared dependencies and links); the load order from the
 * descriptors of the jars that will be loaded. They differ when a new version changes its dependencies.
 */
final class PlanRun {
    record Snapshot(List<PluginInfo> plugins, SelfCheck selfCheck) {
    }

    record Built(Plan plan, PlanContext context) {
    }

    private final JarReview.Services s;
    private final Snapshot snap;
    private final ConfigSnapshot config;
    private final Op op;
    private final boolean all;
    private final OpOptions o;
    private final List<PluginId> targets;
    private final String nameOrFile;
    private final DependencyGraph graph;
    private final WorldGuardFlags flags;
    private final MemberChecks checks;
    private final PlanRisks risks;
    private final List<Reason> refusals = new ArrayList<>();
    private final List<Skip> skipped = new ArrayList<>();
    private Map<PluginId, Map<PluginId, Link>> links = Map.of();

    PlanRun(JarReview.Services services, Snapshot snapshot, ConfigSnapshot config, Op op, boolean all, OpOptions options,
            Collection<PluginId> targets, String nameOrFile) {
        this.s = services;
        this.snap = snapshot;
        this.config = config;
        this.op = op;
        this.all = all;
        this.o = options;
        this.targets = List.copyOf(targets);
        this.nameOrFile = nameOrFile;
        this.graph = DependencyGraph.of(snapshot.plugins());
        this.flags = new WorldGuardFlags(graph, op, all, options);
        this.checks = new MemberChecks(snapshot, op, flags);
        this.risks = new PlanRisks(services, snapshot, op, options);
    }

    CompletableFuture<Built> run() {
        config.blocked().ifPresent(refusals::add);
        if (!snap.selfCheck().ok()) refusals.add(of(ERROR_SELF_CHECK, String.join(", ", snap.selfCheck().missingRequired())));
        CompletableFuture<Built> body;
        try {
            body = op == Op.LOAD ? runLoad() : all ? runAll() : runSingle();
        } catch (Throwable e) {
            body = CompletableFuture.failedFuture(e);
        }
        return body.handle((built, error) -> error == null ? built : internal(error));
    }

    private Built internal(Throwable error) {
        refusals.add(0, PlanReasons.internal(error));
        return finish(graph, List.of(), Map.of());
    }

    // ---- single targets ----

    private CompletableFuture<Built> runSingle() {
        var valid = new ArrayList<PluginId>();
        for (var target : new LinkedHashSet<>(targets)) {
            var found = graph.info(target);
            if (found.isEmpty()) {
                refusals.add(of(REFUSED_NOT_FOUND, target.name()));
                continue;
            }
            var info = found.get();
            var name = info.id().name();
            if (info.isProtected()) refusals.add(of(ERROR_IGNORED, name));
            else if (op == Op.ENABLE && info.state() == PluginState.ENABLED) refusals.add(of(ENABLE_ALREADY_ENABLED, name));
            else if (op == Op.DISABLE && info.state() != PluginState.ENABLED) refusals.add(of(DISABLE_ALREADY_DISABLED, name));
            else valid.add(info.id());
        }
        if (valid.isEmpty()) return CompletableFuture.completedFuture(finish(graph, List.of(), Map.of()));
        var closure = op == Op.ENABLE ? CompletableFuture.completedFuture(alone(valid)) : s.closure().compute(graph, valid, mode());
        return closure.thenCompose(c -> reviewAll(graph, c.members()).thenCompose(reviews -> {
            var because = flags.needWorldGuard(c.members(), reviews);
            return because.isEmpty() ? finishSingle(c, valid, reviews) : withWorldGuard(valid, reviews, because);
        }));
    }

    /**
     * D8: WorldGuard comes along as one more root, and whoever joins it, so that the flags of {@code because} are registered.
     */
    private CompletableFuture<Built> withWorldGuard(List<PluginId> valid, Map<PluginId, Review> known, List<PluginId> because) {
        risks.worldGuardToo(because, flags.worldGuard());
        var roots = new ArrayList<>(valid);
        roots.add(flags.worldGuard());
        return s.closure().compute(graph, roots, mode()).thenCompose(c -> {
            var more = c.members().stream().filter(id -> !known.containsKey(id)).toList();
            return reviewAll(graph, more).thenCompose(added -> {
                var reviews = new LinkedHashMap<>(known);
                reviews.putAll(added);
                return finishSingle(c, valid, reviews);
            });
        });
    }

    private CompletableFuture<Built> finishSingle(DependentsClosure.Result c, List<PluginId> valid, Map<PluginId, Review> reviews) {
        links = c.links();
        noteClosure(c, valid);
        return finishAfterFlags(graph.withLinks(links), c.members(), reviews);
    }

    /**
     * Unload and disable guard against everything that really uses the target, whatever the reload mode says.
     */
    private DependentsMode mode() {
        var mode = o.dependents();
        var guards = op == Op.UNLOAD || op == Op.DISABLE;
        return guards && (mode == DependentsMode.OFF || mode == DependentsMode.REQUIRED_ONLY) ? DependentsMode.LINKED : mode;
    }

    private static DependentsClosure.Result alone(List<PluginId> ids) {
        return new DependentsClosure.Result(ids, Map.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), Map.of());
    }

    private void noteClosure(DependentsClosure.Result c, List<PluginId> valid) {
        if (!c.protectedBlocking().isEmpty()) refusals.add(of(REFUSED_PROTECTED_DEPENDENT, names(c.protectedBlocking())));
        var dependents = c.members().stream().filter(id -> !valid.contains(id)).toList();
        if ((op == Op.UNLOAD || op == Op.DISABLE) && !dependents.isEmpty() && !o.force()) {
            refusals.add(of(REFUSED_HAS_DEPENDENTS, names(dependents)));
        }
        c.protectedSkipped().forEach(id -> skipped.add(new Skip(id, of(SKIP_PROTECTED))));
        risks.closure(c);
    }

    // ---- all ----

    private CompletableFuture<Built> runAll() {
        var candidates = new ArrayList<PluginId>();
        for (var info : snap.plugins()) {
            var running = info.state() == PluginState.ENABLED;
            if (op == Op.ENABLE ? running : !running) {
                if (op == Op.RELOAD || op == Op.RESTART) skipped.add(new Skip(info.id(), of(SKIP_NOT_ENABLED)));
                continue;
            }
            if (info.isProtected()) skipped.add(new Skip(info.id(), of(SKIP_PROTECTED)));
            else candidates.add(info.id());
        }
        if (candidates.isEmpty()) return CompletableFuture.completedFuture(finish(graph, List.of(), Map.of()));
        var closure = op == Op.ENABLE ? CompletableFuture.completedFuture(alone(candidates))
            : s.closure().compute(graph, candidates, DependentsMode.OFF);
        return closure.thenCompose(c -> {
            links = c.links();
            risks.passThrough(c.risks());
            var linked = graph.withLinks(links);
            return reviewAll(linked, candidates).thenCompose(reviews -> {
                var settled = new AllSkips(checks, linked, reviews, skipped).settle(candidates);
                risks.maybeLinked(linked, settled);
                return finishAfterFlags(linked, settled, reviews);
            });
        });
    }

    // ---- load ----

    private CompletableFuture<Built> runLoad() {
        if (nameOrFile == null || nameOrFile.isBlank()) {
            refusals.add(of(ERROR_USAGE, "/plugman load <name>"));
            return CompletableFuture.completedFuture(finish(graph, List.of(), Map.of()));
        }
        return s.async(() -> s.files().scan()).thenCompose(scanned -> {
            var choice = s.files().find(scanned, nameOrFile);
            if (choice instanceof Choice.Refused refused) refusals.add(refused.reason());
            else if (choice instanceof Choice.Invalid invalid) refusals.add(of(REFUSED_JAR_INVALID, invalid.file().fileName(), invalid.problem()));
            if (!(choice instanceof Choice.Found found)) return CompletableFuture.completedFuture(finish(graph, List.of(), Map.of()));
            var id = found.file().id().orElseThrow();
            if (graph.info(id).isPresent()) {
                refusals.add(of(LOAD_ALREADY_LOADED, id.name()));
                return CompletableFuture.completedFuture(finish(graph, List.of(), Map.of()));
            }
            return JarReview.ofChoice(s, op, o, id, Optional.empty(), choice).thenApply(review -> finish(graph, List.of(id), Map.of(id, review)));
        });
    }

    // ---- jars ----

    private CompletableFuture<Map<PluginId, Review>> reviewAll(DependencyGraph g, List<PluginId> bundle) {
        var chooses = op == Op.RELOAD || op == Op.RESTART || op == Op.ENABLE;
        return s.async(() -> chooses ? s.files().scan() : List.<JarFileInfo>of()).thenCompose(scanned -> {
            var futures = new LinkedHashMap<PluginId, CompletableFuture<Review>>();
            for (var id : bundle) {
                var info = g.info(id).orElseThrow();
                futures.put(id, chooses
                    ? JarReview.ofChoice(s, op, o, id, Optional.of(info), s.files().choose(scanned, id, s.stored().origin(info)))
                    : JarReview.ofRunning(s, op, o, info));
            }
            return CompletableFuture.allOf(futures.values().toArray(CompletableFuture[]::new)).thenApply(done -> {
                var reviews = new LinkedHashMap<PluginId, Review>();
                futures.forEach((id, future) -> reviews.put(id, future.join()));
                return reviews;
            });
        });
    }

    // ---- result ----

    /**
     * A WorldGuard that is loaded anew knows no flag of the plugins that stay: they are asked for the feature first (D7).
     */
    private CompletableFuture<Built> finishAfterFlags(DependencyGraph g, List<PluginId> bundle, Map<PluginId, Review> reviews) {
        var left = flags.leftRunning(g, bundle).stream().map(info -> JarReview.ofRunning(s, op, o, info)).toList();
        return CompletableFuture.allOf(left.toArray(CompletableFuture[]::new)).thenApply(done -> {
            risks.flagsLost(flags.worldGuard(), left.stream().map(CompletableFuture::join).filter(WorldGuardFlags::found).map(Review::id).toList());
            return finish(g, bundle, reviews);
        });
    }

    /**
     * @param g      the plugins as they run now, with the link reports
     * @param bundle what goes down and, for operations that load, comes up again
     */
    private Built finish(DependencyGraph g, List<PluginId> bundle, Map<PluginId, Review> reviews) {
        var members = new LinkedHashSet<>(bundle);
        if (!all) for (var id : bundle) checks.problem(id, members, g, reviews).ifPresent(refusals::add);
        var loads = MemberChecks.loads(op);
        var loading = new HashMap<PluginId, JarDescriptor>();
        if (loads) members.forEach(id -> reviews.get(id).descriptor().ifPresent(d -> loading.put(id, d)));
        var effective = LoadGraph.of(snap.plugins(), loading, links);
        var loadOrder = !loads ? List.<PluginId>of() : op == Op.LOAD ? List.copyOf(bundle) : effective.order(bundle);
        var unloadOrder = op == Op.LOAD ? List.<PluginId>of() : reversed(g.order(bundle));
        var jars = new LinkedHashMap<PluginId, Path>();
        var stamps = new LinkedHashMap<PluginId, JarStamp>();
        var findings = new ArrayList<FeatureFinding>();
        for (var id : loads ? loadOrder : reversed(unloadOrder)) {
            var review = reviews.get(id);
            if (loads && review.file().isPresent()) {
                jars.put(id, review.file().get().path());
                stamps.put(id, review.file().get().stamp());
            }
            review.applied().findings().stream().filter(finding -> !flags.settled(finding, members)).forEach(findings::add);
            if (flags.risky(members, review)) risks.flagsClosed(id);
            risks.member(id, review, g, members);
        }
        risks.bundle(effective, bundle, reviews, loadOrder);
        skipped.sort(Comparator.comparingInt(skip -> g.index(skip.id())));
        var touched = new LinkedHashSet<>(unloadOrder);
        touched.addAll(loadOrder);
        var fingerprint = Fingerprints.compute(snap.plugins(), List.copyOf(touched), stamps, config.generation());
        var plan = new Plan(op, targetsOf(bundle), all, o, unloadOrder, loadOrder, jars, findings, skipped, risks.list(),
            refusals.stream().findFirst(), fingerprint);
        return new Built(plan, new PlanContext(g, effective, snap.plugins(), stamps, config.generation(), flags.together(members, reviews)));
    }

    /**
     * The requested plugins under their real names; what is not loaded and cannot be loaded is left out.
     */
    private List<PluginId> targetsOf(List<PluginId> bundle) {
        if (all) return List.of();
        if (op == Op.LOAD) return List.copyOf(bundle);
        return targets.stream().flatMap(id -> graph.info(id).map(PluginInfo::id).stream()).distinct().toList();
    }

    private static List<PluginId> reversed(List<PluginId> ids) {
        var copy = new ArrayList<>(ids);
        Collections.reverse(copy);
        return copy;
    }
}
