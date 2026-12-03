package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.config.ConfigSnapshot;
import kr.hirest.plugman.core.config.ConfigState;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Turns a request into a {@link Plan}, and changes nothing: it reads the plugin list on the main thread, everything else
 * (jar scan, hashes, inspector, link reports) runs on async tasks, and the future is completed off the main thread. A plan
 * with a refusal still lists everything that is known. It reads one config snapshot per plan: the generation goes into the fingerprint, a blocked config is a refusal.
 */
public final class Planner {
    private static final Logger LOG = LoggerFactory.getLogger(Planner.class);

    private record Request(Op op, List<PluginId> targets, boolean all, OpOptions options, String nameOrFile, CompletableFuture<Plan> out) {
    }

    private final Platform platform;
    private final JarReview.Services services;
    private final ConfigState config;
    private final PlanContexts contexts = new PlanContexts();

    public Planner(Platform platform, PluginFiles files, StoredJars stored, ConfigState config) {
        this.platform = platform;
        this.services = new JarReview.Services(platform, files, stored, new DependentsClosure(platform.linkage()),
            new Lru<>(128), new Lru<>(128));
        this.config = config;
    }

    /**
     * Plans an operation on plugins that are listed. {@code all} ignores the targets. Any thread.
     */
    public CompletableFuture<Plan> plan(Op op, Collection<PluginId> targets, boolean all, OpOptions options) {
        return start(op, targets, all, options, null);
    }

    /**
     * Plans {@code load}: a plugin name or a file name of the plugins folder. Any thread.
     */
    public CompletableFuture<Plan> planLoad(String nameOrFile, OpOptions options) {
        return start(Op.LOAD, List.of(), false, options, nameOrFile);
    }

    /**
     * The fingerprint of the plan as the server is now. The plan's jars are looked at where {@code currentJars} says
     * (an update jar is in the plugins folder by then), only name, size and time count. Main thread, a few file stats.
     */
    public String fingerprintNow(Plan plan, Map<PluginId, Path> currentJars) {
        return fingerprint(plan, currentJars, listing());
    }

    private Collection<PluginInfo> listing() {
        if (!platform.tasks().onMain()) throw new IllegalStateException("fingerprintNow runs on the main thread");
        return List.copyOf(platform.plugins());
    }

    private String fingerprint(Plan plan, Map<PluginId, Path> currentJars, Collection<PluginInfo> listing) {
        var members = PlanText.members(plan);
        var stamps = new LinkedHashMap<PluginId, JarStamp>();
        for (var id : members) {
            var path = currentJars.getOrDefault(id, plan.jars().get(id));
            if (path != null) stamps.put(id, JarStamp.of(path));
        }
        return Fingerprints.compute(List.copyOf(listing), members, stamps, config.snapshot().generation());
    }

    /**
     * {@link #fingerprintNow} as the operations use it.
     */
    public FingerprintNow measuring() {
        return new FingerprintNow() {
            @Override
            public String apply(Plan plan, Map<PluginId, Path> jars) {
                return fingerprintNow(plan, jars);
            }

            @Override
            public Set<PluginId> users(Plan plan, PluginId id) {
                return contexts.of(plan).map(context -> context.users(id)).orElse(Set.of());
            }

            @Override
            public List<String> all(List<Plan> plans, Map<PluginId, Path> jars) {
                var listing = listing();
                FingerprintNow one = (plan, where) -> fingerprint(plan, where, listing);
                return one.all(plans, jars);
            }
        };
    }

    /**
     * Cuts a plan into its connected bundles, each a complete plan with its own fingerprint. The bundles share no
     * dependency edge, so none depends on a later one. Skips go to the first bundle. A refused plan and a plan of one bundle
     * come back unchanged. An {@code all} plan object that this planner did not make comes back refused as stale, with a
     * fingerprint that nothing matches: it must never go down as one bundle. Any thread.
     */
    public List<Plan> split(Plan all) {
        var members = PlanText.members(all);
        if (all.refusal().isPresent() || members.size() < 2 || contexts.isBundle(all)) return List.of(all);
        var known = contexts.of(all);
        if (known.isEmpty()) return List.of(all.all() ? stale(all) : all);
        var context = known.get();
        var groups = context.bundles(members);
        if (groups.size() < 2) return List.of(all);
        var groupNames = groups.stream().map(g -> g.stream().map(id -> id.name().toLowerCase(Locale.ROOT)).collect(Collectors.toSet())).toList();
        var plans = new ArrayList<Plan>();
        for (var i = 0; i < groups.size(); i++) {
            var group = groups.get(i);
            var unload = all.unloadOrder().stream().filter(group::contains).toList();
            var load = all.loadOrder().stream().filter(group::contains).toList();
            var jars = new LinkedHashMap<PluginId, Path>();
            all.jars().forEach((id, path) -> {
                if (group.contains(id)) jars.put(id, path);
            });
            var findings = all.findings().stream().filter(f -> group.contains(f.plugin())).toList();
            var index = i;
            var risks = all.risks().stream().filter(r -> belongs(r, index, groupNames)).toList();
            var ids = new LinkedHashSet<>(unload);
            ids.addAll(load);
            var fingerprint = Fingerprints.compute(context.plugins(), List.copyOf(ids), context.stamps(), context.generation());
            var bundle = new Plan(all.op(), all.targets().stream().filter(group::contains).toList(), all.all(), all.options(), unload, load, jars, findings, i == 0 ? all.skipped() : List.of(),
                risks, Optional.empty(), fingerprint);
            contexts.putBundle(bundle, context);
            plans.add(bundle);
        }
        return List.copyOf(plans);
    }

    private static Plan stale(Plan plan) {
        return new Plan(plan.op(), plan.targets(), plan.all(), plan.options(), plan.unloadOrder(), plan.loadOrder(), plan.jars(), plan.findings(),
            plan.skipped(), plan.risks(), Optional.of(Reason.of(MessageKey.ERROR_PLAN_STALE)), Hashes.sha256("stale " + plan.fingerprint()));
    }

    private static boolean belongs(Reason risk, int index, List<Set<String>> groupNames) {
        var mentioned = -1;
        for (var i = 0; i < groupNames.size() && mentioned < 0; i++) if (mentions(risk, groupNames.get(i))) mentioned = i;
        return mentioned < 0 ? index == 0 : mentions(risk, groupNames.get(index));
    }

    private static boolean mentions(Reason risk, Set<String> names) {
        for (Object arg : risk.args()) {
            for (var part : arg.toString().split(" -> ")) if (names.contains(part.trim().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private CompletableFuture<Plan> start(Op op, Collection<PluginId> targets, boolean all, OpOptions options, String nameOrFile) {
        var request = new Request(op, List.copyOf(targets), all, options, nameOrFile, new CompletableFuture<>());
        try {
            platform.tasks().main(() -> snapshot(request));
        } catch (Throwable e) {
            fail(request, e);
        }
        return request.out();
    }

    private void snapshot(Request request) {
        try {
            var snapshot = new PlanRun.Snapshot(List.copyOf(platform.pluginsForPlan()), platform.selfCheck());
            var settings = config.snapshot();
            platform.tasks().async(() -> run(request, snapshot, settings));
        } catch (Throwable e) {
            fail(request, e);
        }
    }

    private void run(Request request, PlanRun.Snapshot snapshot, ConfigSnapshot settings) {
        try {
            services.files().noteLoaded(snapshot.plugins().stream().map(PluginInfo::id).toList());
            new PlanRun(services, snapshot, settings, request.op(), request.all(), request.options(), request.targets(), request.nameOrFile())
                .run().whenComplete((built, error) -> {
                    if (error != null) {
                        fail(request, error);
                        return;
                    }
                    contexts.put(built.plan(), built.context());
                    complete(request, built.plan());
                });
        } catch (Throwable e) {
            fail(request, e);
        }
    }

    /**
     * A plan that could not be made at all is a refusal too (K19).
     */
    private void fail(Request request, Throwable error) {
        LOG.warn("Cannot make a plan", error);
        complete(request, new Plan(request.op(), request.all() ? List.of() : request.targets(), request.all(), request.options(), List.of(), List.of(),
            Map.of(), List.of(), List.of(), List.of(), Optional.of(PlanReasons.internal(error)), Hashes.sha256("no plan")));
    }

    /**
     * Inline only when the server takes no async task any more: an answer on the wrong thread is better than none.
     */
    private void complete(Request request, Plan plan) {
        try {
            platform.tasks().async(() -> request.out().complete(plan));
        } catch (Throwable e) {
            LOG.warn("Cannot answer a plan request on an async task", e);
            request.out().complete(plan);
        }
    }
}
