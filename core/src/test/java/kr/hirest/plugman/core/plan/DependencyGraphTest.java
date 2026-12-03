package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.platform.Link;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static kr.hirest.plugman.core.plan.PlanTestKit.graph;
import static kr.hirest.plugman.core.plan.PlanTestKit.id;
import static kr.hirest.plugman.core.plan.PlanTestKit.ids;
import static kr.hirest.plugman.core.plan.PlanTestKit.names;
import static kr.hirest.plugman.core.plan.PlanTestKit.spec;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DependencyGraphTest {
    private static List<String> order(DependencyGraph graph, String... members) {
        return names(graph.order(ids(members)));
    }

    // ---- order ----

    @Test
    void diamondPutsNeededPluginsFirstAndBreaksTiesByServerPosition() {
        var scrambled = graph(spec("D").required("B", "C"), spec("C").required("A"), spec("B").required("A"), spec("A"));
        assertEquals(List.of("A", "C", "B", "D"), order(scrambled, "D", "C", "B", "A"));
        var tidy = graph(spec("A"), spec("B").required("A"), spec("C").required("A"), spec("D").required("B", "C"));
        assertEquals(List.of("A", "B", "C", "D"), order(tidy, "D", "B", "C", "A"));
    }

    @Test
    void optionalDependenciesOrderToo() {
        var graph = graph(spec("B").optional("A"), spec("A"));
        assertEquals(List.of("A", "B"), order(graph, "B", "A"));
    }

    @Test
    void independentPluginsKeepServerOrder() {
        var graph = graph(spec("C"), spec("A"), spec("B"));
        assertEquals(List.of("C", "A", "B"), order(graph, "B", "A", "C"));
    }

    @Test
    void twoPluginsThatNeedEachOtherFormOneBlockInServerOrder() {
        var graph = graph(spec("A").required("B"), spec("B").required("A"), spec("C").required("A"));
        assertEquals(List.of("A", "B", "C"), order(graph, "C", "B", "A"));
        assertEquals(List.of(List.of("A", "B", "A")), graph.cycles(ids("A", "B", "C")).stream().map(PlanTestKit::names).toList());
    }

    @Test
    void threeCycleGivesItsPathAndDependentsComeAfterTheBlock() {
        var graph = graph(spec("D").required("A"), spec("A").required("B"), spec("B").required("C"), spec("C").required("A"));
        assertEquals(List.of("A", "B", "C", "D"), order(graph, "A", "B", "C", "D"));
        assertEquals(List.of(List.of("A", "B", "C", "A")), graph.cycles(ids("D", "A", "B", "C")).stream().map(PlanTestKit::names).toList());
    }

    @Test
    void noCycleMeansNoCycleList() {
        var graph = graph(spec("A"), spec("B").required("A"));
        assertTrue(graph.cycles(ids("A", "B")).isEmpty());
    }

    @Test
    void onlyEdgesBetweenTheMembersCount() {
        var graph = graph(spec("C").required("B"), spec("B").required("A"), spec("A"));
        assertEquals(List.of("C", "A"), order(graph, "A", "C"));
        assertEquals(List.of("A", "B", "C"), order(graph, "C", "B", "A"));
    }

    @Test
    void unknownIdsAreDropped() {
        var graph = graph(spec("A"));
        assertEquals(List.of("A"), order(graph, "Ghost", "A", "A"));
    }

    @Test
    void orderIsTheSameEveryTime() {
        var graph = graph(spec("E").required("C"), spec("D").required("B"), spec("C"), spec("B").required("A"), spec("A"));
        var first = order(graph, "A", "B", "C", "D", "E");
        for (var i = 0; i < 20; i++) assertEquals(first, order(graph, "E", "D", "C", "B", "A"));
        assertEquals(List.of("C", "E", "A", "B", "D"), first);
    }

    @Test
    void loadBeforeOrdersButDoesNotMakeAUser() {
        var graph = graph(spec("B"), spec("A").loadBefore("B"));
        assertEquals(List.of("A", "B"), order(graph, "B", "A"));
        assertTrue(graph.usersOf(id("A")).isEmpty());
        assertTrue(graph.usersOf(id("B")).isEmpty());
    }

    @Test
    void loadBeforeBeatsAnOptionalEdgeButNeverARequiredOne() {
        var optional = graph(spec("X"), spec("P").optional("X").loadBefore("X"));
        assertEquals(List.of("P", "X"), order(optional, "X", "P"));
        assertEquals(1, optional.usersOf(id("X")).size(), "P is still a dependent of X");
        assertTrue(optional.cycles(ids("X", "P")).isEmpty(), "and the two are no cycle");
        // a required plugin has to be there when the dependent loads, so the reverse order cannot work at runtime
        var required = graph(spec("X"), spec("P").required("X").loadBefore("X"));
        assertEquals(List.of("X", "P"), order(required, "X", "P"));
        assertEquals(List.of("X", "P"), order(required, "P", "X"));
        assertEquals(1, required.usersOf(id("X")).size());
        assertEquals(List.of(List.of("X", "P", "X")), required.cycles(ids("X", "P")).stream().map(PlanTestKit::names).toList(),
            "the contradiction stays visible as a cycle line");
        assertEquals(List.of(List.of("X", "P")), required.components(ids("X", "P")).stream().map(PlanTestKit::names).toList());
        // required through others counts as well
        var transitive = graph(spec("X"), spec("M").required("X"), spec("P").required("M").loadBefore("X"));
        assertEquals(List.of("X", "M", "P"), order(transitive, "P", "M", "X"));
        var linked = graph(spec("X"), spec("P").loadBefore("X")).withLinks(Map.of(id("X"), Map.of(id("P"), new Link("P uses X", true))));
        assertEquals(List.of("P", "X"), order(linked, "X", "P"));
    }

    @Test
    void anUndeclaredLinkedUserLoadsAfterItsTarget() {
        var plain = graph(spec("U"), spec("T"));
        assertEquals(List.of("U", "T"), order(plain, "U", "T"));
        var linked = plain.withLinks(Map.of(id("T"), Map.of(id("U"), new Link("U uses T", true))));
        assertEquals(List.of("T", "U"), order(linked, "U", "T"));
        assertEquals(List.of("U", "T"), order(plain, "U", "T"), "the first graph is not changed");
    }

    // ---- names ----

    @Test
    void namesAreCaseInsensitive() {
        var graph = graph(spec("Vault"), spec("Shop").required("vAuLt"));
        assertEquals(List.of("Shop"), graph.usersOf(id("VAULT")).stream().map(u -> u.user().name()).toList());
    }

    @Test
    void aProvidedNameLeadsToTheEarlierProvider() {
        var graph = graph(spec("X").provides("Economy"), spec("Y").provides("Economy"), spec("Z").required("Economy"));
        assertEquals(Optional.of(id("X")), graph.resolve(id("economy")));
        assertEquals(1, graph.usersOf(id("X")).size());
        assertTrue(graph.usersOf(id("Y")).isEmpty());
        assertEquals(List.of("X", "Y", "Z"), order(graph, "Z", "Y", "X"));
    }

    @Test
    void aRealNameBeatsAProvidedOne() {
        var graph = graph(spec("X").provides("Economy"), spec("Z").required("Economy"), spec("Economy"));
        assertEquals(Optional.of(id("Economy")), graph.resolve(id("Economy")));
        assertTrue(graph.usersOf(id("X")).isEmpty());
        assertEquals(List.of("Z"), graph.usersOf(id("Economy")).stream().map(u -> u.user().name()).toList());
    }

    @Test
    void unknownNamesAndSelfEdgesAreIgnored() {
        var graph = graph(spec("A").required("Ghost", "a").optional("A"));
        assertTrue(graph.resolve(id("Ghost")).isEmpty());
        assertTrue(graph.usersOf(id("A")).isEmpty());
        assertEquals(List.of("A"), order(graph, "A"));
        assertTrue(graph.cycles(ids("A")).isEmpty());
    }

    // ---- users ----

    @Test
    void usersAreEnabledPluginsInServerOrderWithTheWayTheyUseTheTarget() {
        var graph = graph(spec("T"), spec("Off").required("T").disabled(), spec("Req").required("T"), spec("Opt").optional("T"),
            spec("Both").required("T").optional("T"), spec("Free")).withLinks(Map.of(id("T"), Map.of(
            id("Opt"), new Link("opt", false), id("Free"), new Link("free", true), id("Off"), new Link("off", true),
            id("T"), new Link("self", true))));
        var users = graph.usersOf(id("T"));
        assertEquals(List.of("Req", "Opt", "Both", "Free"), users.stream().map(u -> u.user().name()).toList());
        var opt = users.get(1);
        assertTrue(opt.optional() && !opt.required() && opt.linked() && !opt.exact() && opt.declared() && opt.hard());
        var free = users.get(3);
        assertTrue(!free.declared() && free.exact() && free.hard());
        assertTrue(users.get(2).required() && users.get(2).optional());
    }

    @Test
    void aSoftUserWithoutALinkIsNotHard() {
        var graph = graph(spec("T"), spec("Soft").optional("T"));
        assertFalse(graph.usersOf(id("T")).get(0).hard());
    }

    @Test
    void joinRulesPerMode() {
        var requiredUse = new DependencyGraph.Use(id("U"), true, false, Optional.empty());
        var softUse = new DependencyGraph.Use(id("U"), false, true, Optional.empty());
        var softLinked = new DependencyGraph.Use(id("U"), false, true, Optional.of(new Link("x", false)));
        var undeclaredExact = new DependencyGraph.Use(id("U"), false, false, Optional.of(new Link("x", true)));
        var undeclaredLoose = new DependencyGraph.Use(id("U"), false, false, Optional.of(new Link("x", false)));
        record Row(DependencyGraph.Use use, boolean off, boolean requiredOnly, boolean linked, boolean all) {
        }
        for (var row : List.of(new Row(requiredUse, false, true, true, true), new Row(softUse, false, false, false, true),
            new Row(softLinked, false, false, true, true), new Row(undeclaredExact, false, false, true, true),
            new Row(undeclaredLoose, false, false, false, false))) {
            assertEquals(row.off(), DependencyGraph.joins(row.use(), DependentsMode.OFF), row.use() + " OFF");
            assertEquals(row.requiredOnly(), DependencyGraph.joins(row.use(), DependentsMode.REQUIRED_ONLY), row.use() + " REQUIRED_ONLY");
            assertEquals(row.linked(), DependencyGraph.joins(row.use(), DependentsMode.LINKED), row.use() + " LINKED");
            assertEquals(row.all(), DependencyGraph.joins(row.use(), DependentsMode.ALL), row.use() + " ALL");
        }
    }

    // ---- components ----

    @Test
    void componentsGroupConnectedPluginsInOrder() {
        var graph = graph(spec("C"), spec("B").required("A"), spec("A"), spec("D").required("C"), spec("E"));
        var parts = graph.components(ids("E", "D", "C", "B", "A")).stream().map(PlanTestKit::names).toList();
        assertEquals(List.of(List.of("C", "D"), List.of("A", "B"), List.of("E")), parts);
    }
}
