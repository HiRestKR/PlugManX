package kr.hirest.plugman.paper.clean;

import com.google.common.graph.GraphBuilder;
import io.papermc.paper.plugin.entrypoint.dependency.SimpleMetaDependencyTree;
import io.papermc.paper.plugin.provider.PluginProvider;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.engine.TargetRef;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Provider storages, plugin list and dependency tree, with the server's own tree and graph classes. */
class ListCleanersTest {
    private static final Internals INTERNALS = Internals.resolve();

    private static PluginProvider<?> provider(io.papermc.paper.plugin.configuration.PluginMeta meta) {
        return (PluginProvider<?>) Proxy.newProxyInstance(ListCleanersTest.class.getClassLoader(), new Class<?>[]{PluginProvider.class}, (p, m, a) -> switch (m.getName()) {
            case "getMeta" -> meta;
            case "hashCode" -> System.identityHashCode(p);
            case "equals" -> p == a[0];
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void providersAreRemovedFromBothStoragesByMetaIdentity() {
        var meta = FakePlugins.meta("Target");
        var sameName = FakePlugins.meta("Target");
        var mine = provider(meta);
        var lookalike = provider(sameName);
        var plugins = new ArrayList<Object>(List.of(provider(FakePlugins.meta("Other")), mine, lookalike));
        var bootstrap = new LinkedList<Object>(List.of(mine, provider(FakePlugins.meta("Other2"))));
        var step = new ProviderCleaner(() -> List.of(plugins, bootstrap));
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of()));
        assertEquals(List.of(new CleanCount("providers", 2)), report.counts());
        assertEquals(2, plugins.size());
        assertTrue(plugins.contains(lookalike));
        assertEquals(1, bootstrap.size());
        assertTrue(step.fatal());
    }

    @Test
    void aStorageThatCannotRemoveIsAFatalFailure() {
        var meta = FakePlugins.meta("Target");
        var step = new ProviderCleaner(() -> List.of(List.of(provider(meta))));
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(meta, null, List.of()));
        assertTrue(report.fatal());
    }

    @Test
    void thePluginLeavesTheListAndTheNameTableAndProvidedNamesGoToTheNextProvider() {
        var target = FakePlugins.plugin(FakePlugins.meta("Target", List.of("Alias", "Shared"), List.of(), List.of()));
        var heir = FakePlugins.plugin(FakePlugins.meta("Heir", List.of("Shared"), List.of(), List.of()));
        var bystander = FakePlugins.plugin(FakePlugins.meta("Bystander", List.of(), List.of(), List.of()));
        var lookalike = FakePlugins.plugin(FakePlugins.meta("Target", List.of(), List.of(), List.of()));
        var plugins = new ArrayList<Plugin>(List.of(bystander, target, heir, lookalike));
        var names = new HashMap<String, Plugin>(Map.of("target", target, "alias", target, "shared", target, "heir", heir, "bystander", bystander));
        var step = new PluginListCleaner(new Object(), plugins, names);
        var ref = new TargetRef(target.getPluginMeta(), target, List.of());

        var report = new Cleaner(List.of(step), reason -> "").run(ref);

        assertEquals(List.of(new CleanCount("plugin-list", 1)), report.counts());
        assertEquals(List.of(bystander, heir, lookalike), plugins);
        assertSame(heir, names.get("shared"), "handed to the next plugin that provides it");
        assertFalse(names.containsKey("alias"));
        assertNotSame(target, names.get("target"), "the name table no longer points at the old instance");
        assertSame(bystander, names.get("bystander"));
        assertEquals(List.of(), new Cleaner(List.of(step), reason -> "").run(ref).counts(), "idempotent");
        assertTrue(step.fatal());
    }

    @Test
    void withoutAnInstanceNothingIsListed() {
        var plugins = new ArrayList<Plugin>(List.of(FakePlugins.plugin("Other")));
        var step = new PluginListCleaner(new Object(), plugins, new HashMap<>());
        var report = new Cleaner(List.of(step), reason -> "").run(new TargetRef(FakePlugins.meta("Target"), null, List.of()));
        assertEquals(List.of(), report.counts());
        assertEquals(1, plugins.size());
    }

    private final SimpleMetaDependencyTree tree = new SimpleMetaDependencyTree(GraphBuilder.directed().build());

    private Plugin add(String name, List<String> provided, List<String> depends, List<String> soft) {
        var meta = FakePlugins.meta(name, provided, depends, soft);
        tree.add(meta);
        return FakePlugins.plugin(meta);
    }

    @Test
    void theTreeLosesOnlyTheTargetsOutgoingEdgesAndNodesNobodyNeeds() {
        var lib = add("Lib", List.of(), List.of(), List.of());
        var target = add("Target", List.of("Alias"), List.of("Lib"), List.of("Soft"));
        var dependent = add("Dependent", List.of(), List.of("Target"), List.of());
        var other = add("Other", List.of(), List.of("Lib"), List.of());
        var graph = tree.getGraph();
        var supplied = INTERNALS.plugins().dependencies(tree);
        assertTrue(supplied.containsAll(Set.of("Lib", "Target", "Alias", "Dependent", "Other")));
        var step = new DependencyTreeCleaner(() -> tree, INTERNALS.plugins()::dependencies, () -> List.of(lib, target, dependent, other));
        var ref = new TargetRef(target.getPluginMeta(), target, List.of());

        var report = new Cleaner(List.of(step), reason -> "").run(ref);

        assertEquals(List.of(), report.failures());
        assertFalse(graph.hasEdgeConnecting("Target", "Lib"));
        assertFalse(graph.nodes().contains("Soft"), "nobody points at it and nobody supplies it");
        assertFalse(graph.nodes().contains("Alias"));
        assertTrue(graph.hasEdgeConnecting("Dependent", "Target"), "the edge of a dependent survives, unlike MetaDependencyTree.remove");
        assertTrue(graph.hasEdgeConnecting("Other", "Lib"));
        assertTrue(graph.nodes().contains("Lib"));
        assertFalse(supplied.contains("Target") || supplied.contains("Alias"));
        assertTrue(supplied.contains("Lib") && supplied.contains("Dependent"));
        assertEquals(List.of(new CleanCount("dependency-nodes", 5)), report.counts(), "3 edges (Lib, Soft, Alias) and the nodes Soft and Alias");
        assertEquals(List.of(), new Cleaner(List.of(step), reason -> "").run(ref).counts(), "idempotent");
        assertTrue(step.fatal());
    }

    @Test
    void aNameThatAnotherLoadedPluginSuppliesStaysSupplied() {
        var heir = add("Heir", List.of("Alias"), List.of(), List.of());
        var target = add("Target", List.of("Alias"), List.of(), List.of());
        var step = new DependencyTreeCleaner(() -> tree, INTERNALS.plugins()::dependencies, () -> List.of(heir, target));
        new Cleaner(List.of(step), reason -> "").run(new TargetRef(target.getPluginMeta(), target, List.of()));
        assertTrue(INTERNALS.plugins().dependencies(tree).contains("Alias"));
        assertTrue(tree.getGraph().nodes().contains("Alias"));
        assertTrue(tree.getGraph().hasEdgeConnecting("Heir", "Alias"));
    }
}
