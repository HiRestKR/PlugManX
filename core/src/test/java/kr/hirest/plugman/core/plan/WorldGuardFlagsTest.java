package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Skip;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.testkit.FakeConfigState;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static kr.hirest.plugman.core.model.Reason.of;
import static kr.hirest.plugman.core.plan.PlanTestKit.await;
import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static kr.hirest.plugman.core.plan.PlanTestKit.ids;
import static kr.hirest.plugman.core.plan.PlanTestKit.names;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A plugin that registers WorldGuard flags comes up only together with WorldGuard (K31).
 */
class WorldGuardFlagsTest {
    private static final OpOptions LINKED = new OpOptions(false, false, DependentsMode.LINKED);
    private static final OpOptions FORCE = new OpOptions(false, true, DependentsMode.LINKED);
    private static final FakePlugin WG = FakePlugin.of("WorldGuard");

    @TempDir
    Path root;
    private FakePlatform platform;
    private Planner planner;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
        planner = new Planner(platform, new PluginFiles(platform), new StoredJars() {
            @Override
            public Optional<StoredInfo> running(kr.hirest.plugman.core.model.PluginId id) {
                return Optional.empty();
            }

            @Override
            public Optional<Reason> missing(kr.hirest.plugman.core.model.PluginId id) {
                return Optional.empty();
            }

            @Override
            public Path origin(PluginInfo info) {
                return info.jar();
            }
        }, new FakeConfigState());
    }

    @AfterEach
    void noRuleWasBroken() {
        platform.assertClean();
    }

    private static FakePlugin flags(String name) {
        return FakePlugin.of(name).finding(Feature.WORLDGUARD_FLAGS, Support.FORCE_ONLY, "FlagRegistry");
    }

    private Plan plan(Op op, OpOptions options, String... targets) throws Throwable {
        return await(platform, planner.plan(op, ids(targets), false, options));
    }

    private Plan planAll(Op op, OpOptions options) throws Throwable {
        return await(platform, planner.plan(op, List.of(), true, options));
    }

    private static Map<String, Reason> skips(Plan plan) {
        return plan.skipped().stream().collect(Collectors.toMap(skip -> skip.id().name(), Skip::reason));
    }

    private static void refused(MessageKey key, String plugin, Plan plan) {
        assertEquals(Optional.of(of(key, plugin)), plan.refusal());
        assertEquals(List.of(Feature.WORLDGUARD_FLAGS), plan.findings().stream().map(finding -> finding.feature()).toList());
    }

    private static void free(Plan plan) {
        assertEquals(Optional.empty(), plan.refusal());
        assertEquals(List.of(), plan.findings());
        assertFalse(plan.risks().stream().anyMatch(risk -> risk.key() == MessageKey.RISK_WORLDGUARD_FLAGS));
    }

    private static final OpOptions OFF = new OpOptions(false, false, DependentsMode.OFF);

    /** The plan takes WorldGuard along because of these, and nobody was asked for it. */
    private static void together(Plan plan, String because, List<String> targets, List<String> loadOrder) {
        free(plan);
        assertEquals(targets, names(plan.targets()));
        assertEquals(loadOrder, names(plan.loadOrder()));
        assertEquals(Set.copyOf(loadOrder), Set.copyOf(names(plan.unloadOrder())));
        assertEquals(List.of(of(MessageKey.RISK_WORLDGUARD_TOGETHER, because, "WorldGuard")),
            plan.risks().stream().filter(risk -> risk.key() == MessageKey.RISK_WORLDGUARD_TOGETHER).toList());
    }

    @ParameterizedTest
    @EnumSource(value = Op.class, names = {"RELOAD", "RESTART"})
    void aRunningPluginIsReloadedOnlyTogetherWithWorldGuard(Op op) throws Throwable {
        platform.running(WG, flags("F").optional("WorldGuard"));
        platform.linkage().link("F", "WorldGuard", "FlagRegistry", true);
        refused(MessageKey.REFUSED_WORLDGUARD_RELOAD, "F", plan(op, OFF, "F"));
        together(plan(op, LINKED, "F"), "F", List.of("F"), List.of("WorldGuard", "F"));
        var together = plan(op, LINKED, "WorldGuard");
        free(together);
        assertFalse(together.risks().stream().anyMatch(risk -> risk.key() == MessageKey.RISK_WORLDGUARD_TOGETHER), "it was asked for");
        assertEquals(List.of("WorldGuard", "F"), names(together.loadOrder()));
        free(plan(op, LINKED, "F", "WorldGuard"));
    }

    @Test
    void aDependentThatRegistersFlagsIsJudgedAsAMemberOfTheBundle() throws Throwable {
        platform.running(WG, FakePlugin.of("Lib"), flags("F").required("Lib"));
        platform.linkage().link("F", "WorldGuard", "FlagRegistry", true);
        together(plan(Op.RELOAD, LINKED, "Lib"), "F", List.of("Lib"), List.of("WorldGuard", "Lib", "F"));
    }

    @ParameterizedTest
    @EnumSource(value = Op.class, names = {"UNLOAD", "DISABLE"})
    void takingDownIsNoProblem(Op op) throws Throwable {
        platform.running(WG, flags("F"));
        free(plan(op, LINKED, "F"));
    }

    @Test
    void aPluginThatIsDownNeedsARestartBecauseNoCommandTakesBoth() throws Throwable {
        platform.running(WG).disabled(flags("F").optional("WorldGuard"));
        refused(MessageKey.REFUSED_WORLDGUARD_RESTART, "F", plan(Op.ENABLE, LINKED, "F"));
        refused(MessageKey.REFUSED_WORLDGUARD_RESTART, "F", plan(Op.RELOAD, LINKED, "F"));
        assertEquals(List.of("WorldGuard"), names(plan(Op.RELOAD, LINKED, "WorldGuard").loadOrder()), "a reload of WorldGuard leaves it out");
        platform.install(flags("New"));
        refused(MessageKey.REFUSED_WORLDGUARD_RESTART, "New", await(platform, planner.planLoad("New", LINKED)));
    }

    @Test
    void aProtectedWorldGuardMeansARestart() throws Throwable {
        platform.running(WG, flags("F"));
        platform.protect("WorldGuard");
        refused(MessageKey.REFUSED_WORLDGUARD_PROTECTED, "F", plan(Op.RELOAD, LINKED, "F"));
    }

    @Test
    void withoutARunningWorldGuardThereIsNothingToFind() throws Throwable {
        platform.running(flags("F"));
        free(plan(Op.RELOAD, LINKED, "F"));
        platform.disabled(WG);
        free(plan(Op.RELOAD, LINKED, "F"));
        platform.install(flags("New"));
        free(await(platform, planner.planLoad("New", LINKED)));
    }

    @Test
    void forceTriesItAndSaysSo() throws Throwable {
        platform.running(WG, flags("F"));
        var plan = plan(Op.RELOAD, FORCE, "F");
        assertEquals(Optional.empty(), plan.refusal());
        assertTrue(plan.risks().contains(of(MessageKey.RISK_WORLDGUARD_FLAGS, "F")));
        assertEquals(1, plan.findings().size());
        platform.install(flags("New"));
        assertTrue(await(platform, planner.planLoad("New", FORCE)).risks().contains(of(MessageKey.RISK_WORLDGUARD_FLAGS, "New")));
        free(plan(Op.RELOAD, FORCE, "WorldGuard", "F"));
    }

    @Test
    void allTakesBothAndKeepsThemInOneBundleEvenWithoutAnEdge() throws Throwable {
        platform.running(FakePlugin.of("Other"), WG, flags("F"));
        var all = planAll(Op.RELOAD, LINKED);
        free(all);
        assertEquals(List.of(), all.skipped());
        assertEquals(Set.of(Set.of("Other"), Set.of("WorldGuard", "F")),
            planner.split(all).stream().map(part -> Set.copyOf(names(part.loadOrder()))).collect(Collectors.toSet()));
    }

    @Test
    void allSkipsWithTheReasonWhereWorldGuardStays() throws Throwable {
        platform.running(FakePlugin.of("Other"), WG, flags("F").required("WorldGuard"), flags("G"));
        platform.protect("WorldGuard");
        var all = planAll(Op.RELOAD, LINKED);
        assertEquals(List.of("Other"), names(all.loadOrder()));
        for (var name : List.of("F", "G"))
            assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_WORLDGUARD_PROTECTED, name)), skips(all).get(name));
        var forced = planAll(Op.RELOAD, FORCE);
        assertTrue(names(forced.loadOrder()).contains("G"));
        assertTrue(forced.risks().contains(of(MessageKey.RISK_WORLDGUARD_FLAGS, "G")));
    }

    @Test
    void allLeavesOutAFlagPluginWhenWorldGuardItselfIsLeftOut() throws Throwable {
        platform.running(WG.finding(Feature.REGISTRY, Support.REFUSED, "x"), flags("F"));
        var all = planAll(Op.RELOAD, LINKED);
        assertEquals(of(MessageKey.SKIP_REFUSED, of(MessageKey.REFUSED_WORLDGUARD_RESTART, "F")), skips(all).get("F"));
    }

    @Test
    void aReloadOfWorldGuardNamesTheRunningPluginsThatLoseTheirFlags() throws Throwable {
        platform.running(WG, flags("F").optional("WorldGuard"), flags("P").optional("WorldGuard"), FakePlugin.of("NoFlags").optional("WorldGuard"));
        platform.linkage().link("F", "WorldGuard", "FlagRegistry", true);
        platform.protect("P");
        var off = plan(Op.RELOAD, new OpOptions(false, false, DependentsMode.OFF), "WorldGuard");
        assertEquals(Optional.empty(), off.refusal());
        assertTrue(off.risks().contains(of(MessageKey.RISK_WORLDGUARD_LEFT, "WorldGuard", "F, P")), off.risks().toString());
        var linked = plan(Op.RELOAD, LINKED, "WorldGuard");
        assertTrue(linked.risks().contains(of(MessageKey.RISK_WORLDGUARD_LEFT, "WorldGuard", "P")), linked.risks().toString());
        assertFalse(plan(Op.UNLOAD, FORCE, "WorldGuard").risks().stream().anyMatch(risk -> risk.key() == MessageKey.RISK_WORLDGUARD_LEFT));
    }

    @ParameterizedTest
    @EnumSource(value = DependentsMode.class, names = {"LINKED", "ALL", "REQUIRED_ONLY"})
    void worldGuardComesAlongAndWhoeverJoinsItByTheSameMode(DependentsMode mode) throws Throwable {
        platform.running(WG, flags("F"), FakePlugin.of("Req").required("WorldGuard"), FakePlugin.of("Linked").optional("WorldGuard"),
            FakePlugin.of("Soft").optional("WorldGuard"));
        platform.linkage().link("F", "WorldGuard", "FlagRegistry", true).link("Linked", "WorldGuard", "x", true);
        var plan = plan(Op.RELOAD, new OpOptions(false, false, mode), "F");
        var expected = switch (mode) {
            case LINKED -> Set.of("WorldGuard", "F", "Req", "Linked");
            case ALL -> Set.of("WorldGuard", "F", "Req", "Linked", "Soft");
            default -> Set.of("WorldGuard", "F", "Req");
        };
        assertEquals(expected, Set.copyOf(names(plan.loadOrder())));
        free(plan);
        assertEquals(List.of("F"), names(plan.targets()));
        assertEquals("WorldGuard", names(plan.loadOrder()).getFirst());
    }

    @Test
    void whatWorldGuardBringsInMayHaveFlagsAndWhatThatBringsInComesToo() throws Throwable {
        platform.running(WG, flags("F"), flags("Second").required("WorldGuard"), FakePlugin.of("Third").required("Second"), FakePlugin.of("Base"),
            FakePlugin.of("Mid").required("Base"), flags("End").required("Mid"));
        together(plan(Op.RELOAD, LINKED, "F"), "F", List.of("F"), List.of("WorldGuard", "F", "Second", "Third"));
        var chain = plan(Op.RELOAD, LINKED, "Base");
        together(chain, "End", List.of("Base"), List.of("WorldGuard", "Second", "Third", "Base", "Mid", "End"));
    }

    @Test
    void allWhoNeedItAreNamedAndMoreThanThreeAreCounted() throws Throwable {
        platform.running(WG, flags("A"), flags("B"), flags("C"));
        together(plan(Op.RELOAD, LINKED, "C", "A"), "C, A", List.of("C", "A"), List.of("WorldGuard", "A", "C"));
        platform.running(flags("D"), flags("E"));
        var five = plan(Op.RELOAD, LINKED, "A", "B", "C", "D", "E");
        assertTrue(five.risks().contains(of(MessageKey.RISK_WORLDGUARD_TOGETHER, of(MessageKey.RISK_WORLDGUARD_NAMES, "A, B, C", "2"), "WorldGuard")), five.risks().toString());
        assertEquals(List.of("A", "B", "C", "D", "E"), names(five.targets()));
        free(five);
    }

    @Test
    void theBundleThatGrewIsCountedForTheConfirmation() throws Throwable {
        platform.running(WG, flags("F"));
        for (var i = 0; i < 9; i++) platform.running(FakePlugin.of("U" + i).required("WorldGuard"));
        var plan = plan(Op.RELOAD, LINKED, "F");
        assertEquals(11, PlanText.members(plan).size());
        assertTrue(PlanText.needsConfirm(plan, planner::split));
        assertEquals(List.of(plan), planner.split(plan));
    }

    @Test
    void aProtectedUserOfWorldGuardRefusesAndIsNamed() throws Throwable {
        platform.running(WG, flags("F"), FakePlugin.of("P").required("WorldGuard"));
        platform.protect("P");
        assertEquals(Optional.of(of(MessageKey.REFUSED_PROTECTED_DEPENDENT, "P")), plan(Op.RELOAD, LINKED, "F").refusal());
    }

    @Test
    void whatForbidsTheReloadOfWorldGuardIsTheReason() throws Throwable {
        platform.running(WG, flags("F"), FakePlugin.of("Bad").required("WorldGuard"));
        java.nio.file.Files.delete(platform.jar("Bad"));
        assertEquals(Optional.of(of(MessageKey.REFUSED_JAR_MISSING, "Bad")), plan(Op.RELOAD, LINKED, "F").refusal());
    }

    @Test
    void aMemberThatIsDownDoesNotBringWorldGuardButIsCoveredWhenAnotherDoes() throws Throwable {
        platform.running(WG, flags("F")).disabled(flags("Down"));
        refused(MessageKey.REFUSED_WORLDGUARD_RESTART, "Down", plan(Op.RELOAD, LINKED, "Down"));
        together(plan(Op.RELOAD, LINKED, "F", "Down"), "F", List.of("F", "Down"), List.of("WorldGuard", "F", "Down"));
    }

    @Test
    void thePlanWithWorldGuardIsStaleWhenWorldGuardChanges() throws Throwable {
        platform.running(WG, flags("F"));
        var plan = plan(Op.RELOAD, LINKED, "F");
        assertEquals(plan.fingerprint(), platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of())));
        WG.version("9").write(platform.jar("WorldGuard"));
        java.nio.file.Files.setLastModifiedTime(platform.jar("WorldGuard"), java.nio.file.attribute.FileTime.fromMillis(1));
        assertFalse(plan.fingerprint().equals(platform.tasks().callMain(() -> planner.fingerprintNow(plan, Map.of()))));
    }

    @Test
    void anUpdateOfWorldGuardIsTakenToo() throws Throwable {
        platform.running(WG, flags("F"));
        var update = platform.installUpdate(WG.version("2.0"));
        var plan = plan(Op.RELOAD, LINKED, "F");
        assertEquals(update, plan.jars().get(id("WorldGuard")));
        assertTrue(plan.risks().contains(of(MessageKey.RISK_UPDATE_JAR, "WorldGuard", update.getFileName().toString())));
    }

    @Test
    void enableAllKeepsADisabledWorldGuardAndItsFlagPluginsInOneBundle() throws Throwable {
        platform.disabled(WG).disabled(FakePlugin.of("Other")).disabled(flags("F"));
        var all = planAll(Op.ENABLE, LINKED);
        free(all);
        assertEquals(Set.of(Set.of("Other"), Set.of("WorldGuard", "F")),
            planner.split(all).stream().map(part -> Set.copyOf(names(part.loadOrder()))).collect(Collectors.toSet()));
    }

    @Test
    void aPluginThatProvidesWorldGuardIsWorldGuard() throws Throwable {
        platform.disabled(WG).running(FakePlugin.of("Fork").provides("worldguard"), flags("Out"));
        var plan = plan(Op.RELOAD, LINKED, "Out");
        assertEquals(List.of("Fork", "Out"), names(plan.loadOrder()));
        assertTrue(plan.risks().contains(of(MessageKey.RISK_WORLDGUARD_TOGETHER, "Out", "Fork")));
        assertEquals(Optional.of(of(MessageKey.REFUSED_NAME_TAKEN, "worldguard", "WorldGuard")), plan.refusal(), "what forbids its reload is the reason");
    }

    @Test
    void theRealNameOfAProviderIsInTheRiskAndItsUsersLoseTheirFlags() throws Throwable {
        platform.running(FakePlugin.of("Fork").provides("WorldGuard"), flags("F").required("WorldGuard"));
        var plan = plan(Op.RELOAD, LINKED, "F");
        free(plan);
        assertEquals(List.of("Fork", "F"), names(plan.loadOrder()));
        assertTrue(plan.risks().contains(of(MessageKey.RISK_WORLDGUARD_TOGETHER, "F", "Fork")));
        free(plan(Op.RELOAD, LINKED, "Fork"));
        var off = plan(Op.RELOAD, new OpOptions(false, false, DependentsMode.OFF), "Fork");
        assertTrue(off.risks().contains(of(MessageKey.RISK_WORLDGUARD_LEFT, "Fork", "F")), off.risks().toString());
        platform.protect("Fork");
        assertEquals(Optional.of(of(MessageKey.REFUSED_WORLDGUARD_PROTECTED, "F")), plan(Op.RELOAD, LINKED, "F").refusal());
    }

    @Test
    void flagsThatAreOnlyPossibleAreARiskAndNoRefusal() throws Throwable {
        platform.running(WG, FakePlugin.of("F").optional("WorldGuard").finding(Feature.WORLDGUARD_FLAGS_POSSIBLE, Support.WORKS, "shaded.Wrapper"));
        platform.linkage().link("F", "WorldGuard", "x", true);
        var alone = plan(Op.RELOAD, LINKED, "F");
        assertEquals(Optional.empty(), alone.refusal());
        assertTrue(alone.risks().contains(of(MessageKey.RISK_WORLDGUARD_FLAGS, "F")));
        assertEquals(1, alone.findings().size());
        free(plan(Op.RELOAD, LINKED, "WorldGuard"));
        var off = plan(Op.RELOAD, new OpOptions(false, false, DependentsMode.OFF), "WorldGuard");
        assertTrue(off.risks().contains(of(MessageKey.RISK_WORLDGUARD_LEFT, "WorldGuard", "F")));
    }

    @Test
    void theUsersOfAMemberAreKnownToTheOperationAlsoAfterASplit() throws Throwable {
        platform.running(FakePlugin.of("A").provides("Api"), FakePlugin.of("B").optional("Api"), FakePlugin.of("C"), FakePlugin.of("D"));
        platform.linkage().link("C", "A", "x", true);
        var all = planAll(Op.RELOAD, LINKED);
        assertEquals(Set.copyOf(ids("B", "C")), planner.measuring().users(all, id("A")));
        var part = planner.split(all).getFirst();
        assertEquals(Set.copyOf(ids("B", "C")), planner.measuring().users(part, id("A")));
        var copy = new Plan(all.op(), all.targets(), all.all(), all.options(), all.unloadOrder(), all.loadOrder(), all.jars(), all.findings(),
            all.skipped(), all.risks(), all.refusal(), all.fingerprint());
        assertEquals(Set.of(), planner.measuring().users(copy, id("A")));
    }
}
