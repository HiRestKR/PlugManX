package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.platform.Linkage;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static kr.hirest.plugman.core.plan.PlanTestKit.await;
import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static kr.hirest.plugman.core.plan.PlanTestKit.ids;
import static kr.hirest.plugman.core.plan.PlanTestKit.names;
import static kr.hirest.plugman.core.plan.PlanTestKit.snapshot;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependentsClosureTest {
    @TempDir
    Path root;
    private FakePlatform platform;

    @BeforeEach
    void setUp() {
        platform = FakePlatform.server(root);
    }

    private static FakePlugin plugin(String name) {
        return FakePlugin.of(name);
    }

    private DependentsClosure.Result close(DependentsMode mode, String... targets) throws Throwable {
        return await(platform, closure(platform.linkage()).compute(DependencyGraph.of(snapshot(platform)), ids(targets), mode));
    }

    private DependentsClosure closure(Linkage linkage) {
        return new DependentsClosure(linkage);
    }

    private int asked() {
        return platform.log().lines("users").size();
    }

    /**
     * A is required by B, softly used by C (no link) and D (non-exact link), and used without declaration by E (exact
     * link) and F (not exact).
     */
    private void mixedUsers() {
        platform.running(plugin("A"), plugin("B").required("A"), plugin("C").optional("A"), plugin("D").optional("A"),
            plugin("E"), plugin("F"));
        platform.linkage().link("D", "A", "package", false).link("E", "A", "class", true).link("F", "A", "package", false);
    }

    @Test
    void linkedTakesRequiredSoftWithLinkAndExactUndeclaredUsers() throws Throwable {
        mixedUsers();
        var result = close(DependentsMode.LINKED, "A");
        assertEquals(List.of("A", "B", "D", "E"), names(result.members()));
        assertEquals(id("A"), result.joined().get(id("D")).target());
        assertEquals(List.of(new DependentsClosure.UserOf(id("E"), id("A"))), result.undeclared());
        assertEquals(List.of(new DependentsClosure.UserOf(id("F"), id("A"))), result.maybeLinked());
        assertTrue(result.leftRunning().isEmpty());
        platform.assertClean();
    }

    @Test
    void requiredOnlyLeavesLinkedUsersRunning() throws Throwable {
        mixedUsers();
        var result = close(DependentsMode.REQUIRED_ONLY, "A");
        assertEquals(List.of("A", "B"), names(result.members()));
        assertEquals(List.of("D", "E"), names(result.leftRunning()));
        assertEquals(List.of(new DependentsClosure.UserOf(id("F"), id("A"))), result.maybeLinked());
        assertTrue(result.undeclared().isEmpty());
    }

    @Test
    void offTakesNobodyAlongButStillAsksTheLinkageAndNamesWhoStaysRunning() throws Throwable {
        mixedUsers();
        var result = close(DependentsMode.OFF, "A");
        assertEquals(List.of("A"), names(result.members()));
        assertEquals(List.of("B", "D", "E"), names(result.leftRunning()));
        assertEquals(1, asked());
    }

    @Test
    void allTakesEveryDeclaredAndEveryExactUser() throws Throwable {
        mixedUsers();
        var result = close(DependentsMode.ALL, "A");
        assertEquals(List.of("A", "B", "C", "D", "E"), names(result.members()));
        assertEquals(List.of(new DependentsClosure.UserOf(id("E"), id("A"))), result.undeclared());
        assertEquals(List.of(new DependentsClosure.UserOf(id("F"), id("A"))), result.maybeLinked(), "not exact: a risk only (K17)");
        assertTrue(result.leftRunning().isEmpty());
    }

    @Test
    void theSameRuleAppliesAtEveryHopAndEveryMemberIsAsked() throws Throwable {
        platform.running(plugin("A"), plugin("B").required("A"), plugin("C").required("B"), plugin("D").optional("B"), plugin("E"));
        platform.linkage().link("D", "B", "class", false).link("E", "C", "class", true);
        var linked = close(DependentsMode.LINKED, "A");
        assertEquals(List.of("A", "B", "C", "D", "E"), names(linked.members()));
        assertEquals(5, asked(), "one report per member");
        platform.log().clear();
        var requiredOnly = close(DependentsMode.REQUIRED_ONLY, "A");
        assertEquals(List.of("A", "B", "C"), names(requiredOnly.members()));
        assertEquals(List.of("D", "E"), names(requiredOnly.leftRunning()));
        assertEquals(3, asked());
    }

    @Test
    void disabledPluginsAreNeverUsersAndADisabledTargetIsNotAsked() throws Throwable {
        platform.running(plugin("A"), plugin("B").required("A")).disabled(plugin("Off").required("A")).disabled(plugin("X"));
        platform.linkage().link("Off", "A", "class", true);
        assertEquals(List.of("A", "B"), names(close(DependentsMode.ALL, "A").members()));
        platform.log().clear();
        assertEquals(List.of("X"), names(close(DependentsMode.ALL, "X").members()));
        assertEquals(0, asked());
    }

    @Test
    void protectedPluginsBlockOrStayAndNothingFollowsThem() throws Throwable {
        platform.running(plugin("A"), plugin("P").required("A"), plugin("Q").optional("A"), plugin("R").optional("A"),
            plugin("S"), plugin("After").required("Q")).protect("P", "Q", "R", "S");
        platform.linkage().link("R", "A", "class", false).link("S", "A", "package", false);
        var linked = close(DependentsMode.LINKED, "A");
        assertEquals(List.of("A"), names(linked.members()));
        assertEquals(List.of("P", "R"), names(linked.protectedBlocking()));
        assertTrue(linked.protectedSkipped().isEmpty(), "a soft user without a link does not join in LINKED");
        assertEquals(List.of(new DependentsClosure.UserOf(id("S"), id("A"))), linked.maybeLinked());
        var all = close(DependentsMode.ALL, "A");
        assertEquals(List.of("A"), names(all.members()));
        assertEquals(List.of("P", "R"), names(all.protectedBlocking()));
        assertEquals(List.of("Q"), names(all.protectedSkipped()));
        assertFalse(names(all.members()).contains("After"), "nothing follows a protected plugin");
        assertTrue(all.leftRunning().isEmpty());
    }

    @Test
    void riskLinesOfTheReportsArePassedThroughOnce() throws Throwable {
        platform.running(plugin("A"), plugin("B").required("A"));
        var shared = new Reason(MessageKey.RISK_SHARED_CLASSES, List.of("A", "Z"));
        var service = new Reason(MessageKey.RISK_SERVICE, List.of("B"));
        platform.linkage().risk("A", shared).risk("B", shared).risk("B", service);
        assertEquals(List.of(shared, service), close(DependentsMode.LINKED, "A").risks());
    }

    @Test
    void theResultKeepsEveryReport() throws Throwable {
        mixedUsers();
        var result = close(DependentsMode.LINKED, "A");
        assertEquals(new TreeSet<>(List.of("D", "E", "F")), new TreeSet<>(names(result.links().get(id("A")).keySet())));
        assertEquals(new TreeSet<>(List.of("A", "B", "D", "E")), new TreeSet<>(names(result.links().keySet())));
    }

    @Test
    void unknownTargetsAreIgnored() throws Throwable {
        platform.running(plugin("A"));
        var result = close(DependentsMode.ALL, "Ghost");
        assertTrue(result.members().isEmpty());
        assertEquals(0, asked());
    }

    @Test
    void theFutureStaysOpenUntilTheLinkageAnswers() throws Throwable {
        mixedUsers();
        var future = closure(platform.linkage()).compute(DependencyGraph.of(snapshot(platform)), ids("A"), DependentsMode.LINKED);
        assertFalse(future.isDone());
        assertEquals(List.of("A", "B", "D", "E"), names(await(platform, future).members()));
        platform.assertClean();
    }

    // ---- nothing is kept between plans ----

    @Test
    void everyPlanAsksAgainBecauseAReportDependsOnWhatIsLoadedNow() throws Throwable {
        platform.running(plugin("A"), plugin("Soft").optional("A"));
        var first = close(DependentsMode.LINKED, "A");
        assertEquals(List.of("A"), names(first.members()), "not linked yet");
        platform.linkage().link("Soft", "A", "class", false);
        var second = close(DependentsMode.LINKED, "A");
        assertEquals(List.of("A", "Soft"), names(second.members()), "linked now, with unchanged jars");
        assertEquals(3, asked(), "A once in plan 1, A and Soft in plan 2");
    }

    @Test
    void aMemberIsAskedOnceInOneComputation() throws Throwable {
        mixedUsers();
        close(DependentsMode.LINKED, "A");
        assertEquals(4, asked());
    }

    // ---- failure ----

    @Test
    void aFailingLinkageFailsTheClosureAndIsNotRemembered() throws Throwable {
        mixedUsers();
        var calls = new AtomicInteger();
        Linkage flaky = (target, jar, candidates) -> {
            if (calls.incrementAndGet() == 1) return CompletableFuture.failedFuture(new IllegalStateException("boom"));
            return platform.linkage().users(target, jar, candidates);
        };
        var failed = closure(flaky).compute(DependencyGraph.of(snapshot(platform)), ids("A"), DependentsMode.LINKED);
        platform.tasks().runUntilIdle();
        var error = assertThrows(ExecutionException.class, failed::get);
        assertEquals("boom", error.getCause().getMessage());
        var retry = await(platform, closure(flaky).compute(DependencyGraph.of(snapshot(platform)), ids("A"), DependentsMode.LINKED));
        assertEquals(List.of("A", "B", "D", "E"), names(retry.members()));
    }

    @Test
    void aLinkageThatThrowsFailsTheClosure() throws Throwable {
        platform.running(plugin("A"));
        Linkage broken = (target, jar, candidates) -> {
            throw new IllegalStateException("bang");
        };
        var failed = closure(broken).compute(DependencyGraph.of(snapshot(platform)), ids("A"), DependentsMode.LINKED);
        platform.tasks().runUntilIdle();
        assertEquals("bang", assertThrows(ExecutionException.class, failed::get).getCause().getMessage());
    }
}
