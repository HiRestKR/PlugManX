package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.JarInspector;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.platform.Platform;
import kr.hirest.plugman.core.testkit.FakeConfigState;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static kr.hirest.plugman.core.model.Reason.of;
import static kr.hirest.plugman.core.plan.PlanTestKit.await;
import static kr.hirest.plugman.core.plan.PlanTestKit.graph;
import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static kr.hirest.plugman.core.plan.PlanTestKit.ids;
import static kr.hirest.plugman.core.plan.PlanTestKit.names;
import static kr.hirest.plugman.core.plan.PlanTestKit.spec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One group of tests per defect that the review of the planner found; the number is the number of the finding.
 */
class PlannerFindingsTest {
    private static final OpOptions LINKED = new OpOptions(false, false, DependentsMode.LINKED);
    private static final OpOptions FORCE = new OpOptions(false, true, DependentsMode.LINKED);

    private static final class NothingStored implements StoredJars {
        @Override
        public Optional<StoredInfo> running(PluginId id) {
            return Optional.empty();
        }

        @Override
        public Optional<Reason> missing(PluginId id) {
            return Optional.empty();
        }

        @Override
        public Path origin(PluginInfo info) {
            return info.jar();
        }
    }

    @TempDir
    Path root;
    private FakePlatform platform;
    private Planner planner;
    private FakeConfigState config;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        config = new FakeConfigState();
        planner = planner(platform);
    }

    @AfterEach
    void noRuleWasBroken() {
        platform.assertClean();
    }

    private Planner planner(Platform on) {
        return new Planner(on, new PluginFiles(on), new NothingStored(), config);
    }

    private void running(FakePlugin... plugins) throws IOException {
        platform.running(plugins);
        for (var plugin : plugins) Files.setLastModifiedTime(platform.jar(plugin.name()), FileTime.from(Instant.parse("2020-01-01T00:00:00Z")));
    }

    private Plan plan(Op op, OpOptions options, String... targets) throws Throwable {
        return await(platform, planner.plan(op, ids(targets), false, options));
    }

    private Plan planAll(Op op) throws Throwable {
        return await(platform, planner.plan(op, List.of(), true, LINKED));
    }

    private static FakePlugin p(String name) {
        return FakePlugin.of(name);
    }

    private static Map<String, Reason> reasons(Plan plan) {
        return plan.skipped().stream().collect(Collectors.toMap(s -> s.id().name(), Skip::reason));
    }

    /**
     * The fake platform with one method that answers or throws what the test says.
     */
    private Planner plannerWith(String method, Object answer) {
        return planner((Platform) Proxy.newProxyInstance(Platform.class.getClassLoader(), new Class<?>[]{Platform.class}, (self, m, args) -> {
            if (m.getName().equals(method)) {
                if (answer instanceof Error error) throw error;
                return answer;
            }
            try {
                return m.invoke(platform, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }));
    }

    private abstract class Inspector implements JarInspector {
        private final JarInspector real = platform.inspector();

        @Override
        public JarDescriptor descriptor(Path jar) throws IOException {
            return real.descriptor(jar);
        }
    }

    private Plan withError(String method, Object answer, Op op, boolean all) throws Throwable {
        var future = plannerWith(method, answer).plan(op, all ? List.of() : ids("A"), all, LINKED);
        return await(platform, future);
    }

    private static void refusedAs(String cause, Plan plan) {
        assertEquals(Optional.of(of(MessageKey.ERROR_INTERNAL, cause)), plan.refusal());
    }

    // ---- 1 ----

    @Test
    void finding1aRequiredEdgeDecidesInsideABlockOfSoftEdges() throws Throwable {
        running(p("X").optional("Y"), p("Y").optional("X"));
        platform.installUpdate(p("X").version("2").required("Y"));
        assertEquals(List.of("Y", "X"), names(plan(Op.RELOAD, LINKED, "X", "Y").loadOrder()));
    }

    @Test
    void finding1theUnloadOrderFollowsTheRequiredEdgeInsideABlock() throws Throwable {
        running(p("X").required("Y"), p("Y").optional("X"));
        var plan = plan(Op.RELOAD, LINKED, "X", "Y");
        assertEquals(List.of("X", "Y"), names(plan.unloadOrder()));
        assertEquals(List.of("Y", "X"), names(plan.loadOrder()));
    }

    @Test
    void finding1aStaleLinkIsNoCycleWhenTheUpdateTurnsTheDependencyAround() throws Throwable {
        running(p("B"), p("A").optional("B"));
        platform.linkage().link("A", "B", "x", true);
        platform.installUpdate(p("A").version("2"));
        platform.installUpdate(p("B").version("2").required("A"));
        var plan = plan(Op.RELOAD, LINKED, "B");
        assertEquals(List.of("A", "B"), names(plan.loadOrder()));
        assertEquals(List.of("A", "B"), names(plan.unloadOrder()), "the running A uses the running B");
        assertTrue(plan.risks().stream().noneMatch(r -> r.key() == MessageKey.RISK_CYCLE), plan.risks().toString());
    }

    @Test
    void finding1loadBeforeBeatsADeclaredEdgeToTheSamePluginAndServerOrderIsTheLast() {
        var g = graph(spec("A").optional("B").loadBefore("B"), spec("B"), spec("C").required("D"), spec("D").required("C"));
        assertEquals(List.of("A", "B", "C", "D"), names(g.order(ids("A", "B", "C", "D"))));
        var long1 = graph(spec("M").optional("N"), spec("N").optional("O"), spec("O").required("P"), spec("P").optional("M"));
        var order = names(long1.order(ids("M", "N", "O", "P")));
        assertTrue(order.indexOf("P") < order.indexOf("O"), order.toString());
    }

    // ---- 2 ----

    @Test
    void finding2enableAllLeavesOutThePluginWhoseDependencyWasSkipped() throws Throwable {
        platform.disabled(p("B")).disabled(p("A").required("B")).disabled(p("C").required("A")).disabled(p("D"));
        Files.delete(platform.jar("B"));
        var plan = planAll(Op.ENABLE);
        assertEquals(List.of("D"), names(plan.loadOrder()));
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_MISSING_DEPENDENCY, "B")), reasons(plan).get("A"));
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_MISSING_DEPENDENCY, "A")), reasons(plan).get("C"));
    }

    @Test
    void finding2reloadAllLeavesOutThePluginWhoseNewDependencyIsOnlyInASkippedUpdate() throws Throwable {
        running(p("A"), p("B"));
        platform.installUpdate(p("A").version("2").required("X"));
        platform.installUpdate(p("B").version("2").provides("X").finding(Feature.REGISTRY, Support.FORCE_ONLY, "e"));
        var plan = planAll(Op.RELOAD);
        assertTrue(plan.loadOrder().isEmpty() && plan.unloadOrder().isEmpty());
        assertEquals(of(MessageKey.SKIP_RESTART_NEEDED), reasons(plan).get("B"));
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_MISSING_DEPENDENCY, "X")), reasons(plan).get("A"));
    }

    @Test
    void finding2aSkippedPluginKeepsItsOldNames() throws Throwable {
        running(p("B").provides("Eco"), p("A"));
        platform.installUpdate(p("A").version("2").provides("B2"));
        platform.installUpdate(p("B").version("2").finding(Feature.REGISTRY, Support.FORCE_ONLY, "e"));
        running(p("C"));
        platform.installUpdate(p("C").version("2").provides("B"));
        var plan = planAll(Op.RELOAD);
        assertEquals(List.of("A"), names(plan.loadOrder()));
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_NAME_TAKEN, "B", "B")), reasons(plan).get("C"));
    }

    @Test
    void finding2aClashWithAnUpdateThatIsSkippedAnywayCostsNobodyTheReload() throws Throwable {
        running(p("A"), p("B"));
        platform.installUpdate(p("B").version("2").provides("A").finding(Feature.REGISTRY, Support.FORCE_ONLY, "e"));
        assertEquals(List.of("A"), names(planAll(Op.RELOAD).loadOrder()));
    }

    // ---- 3 ----

    @Test
    void finding3aRunningPluginIsInspectedForEveryPlan() throws Throwable {
        running(p("A"));
        var found = new ArrayList<FeatureFinding>();
        var pl = plannerWith("inspector", new Inspector() {
            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) {
                return List.copyOf(found);
            }
        });
        assertTrue(await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED)).refusal().isEmpty());
        found.add(new FeatureFinding(id("A"), Feature.WORLD_GENERATOR, Support.FORCE_ONLY, "world"));
        assertEquals(Optional.of(of(MessageKey.REFUSED_WORLD_GENERATOR, "A", "world")), await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED)).refusal());
        found.clear();
        assertTrue(await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED)).refusal().isEmpty(), "the refusal goes with the world");
    }

    // ---- 4 ----

    @Test
    void finding4anErrorOfTheLinkageIsARefusal() throws Throwable {
        running(p("A"));
        Linkage broken = (target, jar, candidates) -> {
            throw new NoSuchMethodError("internal");
        };
        refusedAs("java.lang.NoSuchMethodError: internal", withError("linkage", broken, Op.RELOAD, false));
        refusedAs("java.lang.NoSuchMethodError: internal", withError("linkage", broken, Op.RELOAD, true));
        Linkage none = (target, jar, candidates) -> null;
        assertTrue(withError("linkage", none, Op.RELOAD, false).refusal().isPresent());
    }

    @Test
    void finding4anErrorOfThePlatformOnMainIsARefusal() throws Throwable {
        running(p("A"));
        refusedAs("java.lang.NoClassDefFoundError: gone", withError("pluginsForPlan", new NoClassDefFoundError("gone"), Op.RELOAD, false));
        refusedAs("java.lang.OutOfMemoryError", withError("selfCheck", new OutOfMemoryError(), Op.RELOAD, true));
        refusedAs("java.lang.StackOverflowError", withError("updateDirectory", new StackOverflowError(), Op.RELOAD, false));
    }

    @Test
    void finding4anErrorOfTheInspectorIsARefusal() throws Throwable {
        running(p("A"));
        refusedAs("java.lang.StackOverflowError", withError("inspector", new Inspector() {
            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) {
                throw new StackOverflowError();
            }
        }, Op.UNLOAD, false));
        var real = platform.inspector();
        var plan = withError("inspector", new JarInspector() {
            @Override
            public JarDescriptor descriptor(Path jar) {
                throw new NoClassDefFoundError("x");
            }

            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
                return real.inspect(jar, op, running);
            }
        }, Op.RELOAD, false);
        assertEquals(Optional.of(of(MessageKey.REFUSED_JAR_INVALID, "A.jar",
            of(MessageKey.REASON_BAD_DESCRIPTOR, "java.lang.NoClassDefFoundError: x"))), plan.refusal());
    }

    @Test
    void finding4aServerThatTakesNoTaskAnswersWithARefusal() {
        var future = plannerWith("tasks", new NoClassDefFoundError("tasks")).plan(Op.RELOAD, ids("A"), false, LINKED);
        assertTrue(future.isDone());
        refusedAs("java.lang.NoClassDefFoundError: tasks", future.join());
    }

    // ---- 7 ----

    @Test
    void finding7aBrokenFileOfTheRunningJarIsNotReplacedByAnOlderCopy() throws Throwable {
        running(p("A").version("2"));
        p("A").version("1").write(platform.pluginsDirectory().resolve("A-old.jar"));
        Files.writeString(platform.jar("A"), "half upload");
        assertEquals(Optional.of(of(MessageKey.REFUSED_DUPLICATE_JAR, "A-old.jar, A.jar")), plan(Op.RELOAD, LINKED, "A").refusal());
    }

    // ---- 8 ----

    @Test
    void finding8anUndeclaredUserWithPackageEvidenceIsOnlyARiskInAll() throws Throwable {
        running(p("B"), p("P"), p("Q"));
        platform.protect("P");
        platform.linkage().link("P", "B", "pkg", false).link("Q", "B", "pkg", false);
        var plan = planAll(Op.RELOAD);
        assertEquals(List.of("B", "Q"), names(plan.loadOrder()));
        assertTrue(plan.risks().contains(of(MessageKey.RISK_MAYBE_LINKED, "P", "B")), plan.risks().toString());
        assertFalse(plan.risks().contains(of(MessageKey.RISK_MAYBE_LINKED, "Q", "B")), "Q is reloaded too");
        platform.linkage().link("P", "B", "class", true);
        assertEquals(List.of("Q"), names(planAll(Op.RELOAD).loadOrder()), "an exact link still counts");
    }

    @Test
    void finding8aDeclaredSoftUserWithPackageEvidenceStaysHard() throws Throwable {
        running(p("B"), p("P").optional("B"));
        platform.protect("P");
        platform.linkage().link("P", "B", "pkg", false);
        assertEquals(of(MessageKey.SKIP_DEPENDENT_SKIPPED), reasons(planAll(Op.RELOAD)).get("B"));
    }

    // ---- 11 ----

    @Test
    void finding11aJarThatCouldNotBeReadOnceIsReadAgain() throws Throwable {
        running(p("A"));
        var failures = new ArrayList<Throwable>(List.of(new AccessDeniedException("x"), new IllegalStateException("busy"), new NoClassDefFoundError("x")));
        var real = platform.inspector();
        var pl = plannerWith("inspector", new JarInspector() {
            @Override
            public JarDescriptor descriptor(Path jar) throws IOException {
                if (failures.isEmpty()) return real.descriptor(jar);
                switch (failures.removeFirst()) {
                    case IOException e -> throw e;
                    case RuntimeException e -> throw e;
                    case Throwable e -> throw (Error) e;
                }
            }

            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
                return real.inspect(jar, op, running);
            }
        });
        for (var i = 0; i < 3; i++) {
            assertEquals(MessageKey.REFUSED_JAR_INVALID, await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED)).refusal().orElseThrow().key());
        }
        assertTrue(await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED)).refusal().isEmpty());
        await(platform, pl.plan(Op.RELOAD, ids("A"), false, LINKED));
        assertEquals(1, platform.log().lines("descriptor").size(), "what could be read is cached");
    }

    @Test
    void finding11aDamagedJarIsReadOnce() throws Throwable {
        running(p("A"));
        Files.writeString(platform.jar("A"), "not a zip");
        plan(Op.RELOAD, LINKED, "A");
        plan(Op.RELOAD, LINKED, "A");
        assertEquals(1, platform.log().lines("descriptor").size());
    }

    // ---- 12 ----

    @Test
    void finding12anInspectorThatThrowsForUnloadOrDisableIsARefusalAndWithForceARisk() throws Throwable {
        running(p("A"), p("B"));
        var pl = plannerWith("inspector", new Inspector() {
            @Override
            public List<FeatureFinding> inspect(Path jar, Op op, Optional<PluginInfo> running) throws IOException {
                if (running.orElseThrow().id().equals(id("A"))) throw new IOException("no answer");
                return List.of();
            }
        });
        var reason = of(MessageKey.ERROR_INTERNAL, "no answer");
        for (var op : List.of(Op.UNLOAD, Op.DISABLE)) {
            assertEquals(Optional.of(reason), await(platform, pl.plan(op, ids("A"), false, LINKED)).refusal());
            var forced = await(platform, pl.plan(op, ids("A"), false, FORCE));
            assertTrue(forced.refusal().isEmpty());
            assertTrue(forced.risks().contains(reason));
            var all = await(platform, pl.plan(op, List.of(), true, LINKED));
            assertEquals(List.of("B"), names(all.unloadOrder()));
            assertEquals(of(MessageKey.SKIP_REFUSED, reason), reasons(all).get("A"));
        }
    }

    @Test
    void finding12aMissingOrBrokenJarHidesNoFindingOfTheLiveServer() throws Throwable {
        running(p("Gone"), p("Broken"), p("Free"));
        platform.inspector().live("Gone", Feature.WORLD_GENERATOR, Support.FORCE_ONLY, "w").live("Broken", Feature.WORLD_GENERATOR, Support.FORCE_ONLY, "w");
        Files.delete(platform.jar("Gone"));
        Files.delete(platform.jar("Free"));
        Files.writeString(platform.jar("Broken"), "x");
        assertEquals(Optional.of(of(MessageKey.REFUSED_WORLD_GENERATOR, "Gone", "w")), plan(Op.UNLOAD, LINKED, "Gone").refusal());
        assertEquals(Optional.of(of(MessageKey.REFUSED_WORLD_GENERATOR, "Broken", "w")), plan(Op.DISABLE, LINKED, "Broken").refusal());
        assertTrue(plan(Op.UNLOAD, FORCE, "Gone").refusal().isEmpty());
        assertTrue(plan(Op.UNLOAD, LINKED, "Free").refusal().isEmpty(), "a missing jar alone does not stop an unload");
    }

    // ---- 9 ----

    @Test
    void finding9aBigPlanCanBeSplitAsOftenAsNeeded() throws Throwable {
        var many = new FakePlugin[70];
        for (var i = 0; i < many.length; i++) many[i] = p("P" + i);
        running(many);
        var plan = planAll(Op.RELOAD);
        var first = planner.split(plan);
        assertEquals(70, first.size());
        for (var i = 0; i < 70; i++) plan(Op.RELOAD, LINKED, "P" + i);
        assertEquals(first, planner.split(plan), "after another split and 70 other plans");
    }

    @Test
    void finding9anAllPlanThatThePlannerDoesNotKnowIsStaleAndNeverOneBundle() throws Throwable {
        running(p("A"), p("B"));
        var plan = await(platform, planner(platform).plan(Op.RELOAD, List.of(), true, LINKED));
        var parts = planner.split(plan);
        assertEquals(1, parts.size());
        assertEquals(Optional.of(of(MessageKey.ERROR_PLAN_STALE)), parts.getFirst().refusal());
        var now = platform.tasks().callMain(() -> planner.fingerprintNow(parts.getFirst(), Map.of()));
        assertFalse(now.equals(parts.getFirst().fingerprint()), "GATE must not let it through either");
    }

    @Test
    void finding9aBundleIsNotCutAgain() throws Throwable {
        running(p("A"), p("B").required("A"), p("C"));
        for (var part : planner.split(planAll(Op.RELOAD))) assertEquals(List.of(part), planner.split(part));
    }

    @Test
    void finding9aPlanIsSplitByItsOwnLinksNotByThoseOfALaterPlanWithTheSameFingerprint() throws Throwable {
        running(p("A"), p("B"), p("C"));
        platform.linkage().link("B", "A", "class", true);
        var first = planAll(Op.RELOAD);
        platform.linkage().link("C", "B", "class", true);
        var second = planAll(Op.RELOAD);
        assertEquals(first.fingerprint(), second.fingerprint());
        var bundles = planner.split(first).stream().map(part -> Set.copyOf(names(part.loadOrder()))).toList();
        assertEquals(List.of(Set.of("A", "B"), Set.of("C")), bundles);
        assertEquals(1, planner.split(second).size());
    }
}
