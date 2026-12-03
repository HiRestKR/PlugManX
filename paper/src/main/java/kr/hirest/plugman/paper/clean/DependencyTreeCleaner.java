package kr.hirest.plugman.paper.clean;

import io.papermc.paper.plugin.entrypoint.dependency.MetaDependencyTree;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.paper.check.PluginLists;
import org.bukkit.plugin.Plugin;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Design step 14: takes the target out of the server's dependency tree without {@code MetaDependencyTree.remove}, whose
 * {@code removeNode} also drops the edges of its dependents (and Spigot dependents use them to reach libraries). Only
 * the outgoing edges of the target and of the names it provided are removed; a node stays while someone still points at
 * it or while the set of supplied names holds it, which is the state of a start without the plugin. The target's own and
 * provided names leave that set unless another loaded plugin supplies them. A failure is fatal. Main thread.
 */
public final class DependencyTreeCleaner implements CleanStep {
    private final Supplier<? extends MetaDependencyTree> tree;
    private final Function<MetaDependencyTree, Set<String>> supplied;
    private final Supplier<? extends List<? extends Plugin>> loaded;

    public DependencyTreeCleaner(PluginLists lists) {
        this(lists::dependencyTree, lists::dependencies, lists::plugins);
    }

    DependencyTreeCleaner(Supplier<? extends MetaDependencyTree> tree, Function<MetaDependencyTree, Set<String>> supplied,
                          Supplier<? extends List<? extends Plugin>> loaded) {
        this.tree = Objects.requireNonNull(tree, "tree");
        this.supplied = Objects.requireNonNull(supplied, "supplied");
        this.loaded = Objects.requireNonNull(loaded, "loaded");
    }

    @Override
    public String name() {
        return "dependency-tree";
    }

    @Override
    public boolean fatal() {
        return true;
    }

    @Override
    public void run(CleanRun run) {
        var target = run.target();
        var dependencies = tree.get();
        var graph = dependencies.getGraph();
        var names = supplied.apply(dependencies);
        var ownName = target.meta().getName();
        var own = new LinkedHashSet<String>();
        own.add(ownName);
        own.addAll(target.meta().getProvidedPlugins());

        for (var name : own) if (!suppliedByAnother(target.meta(), target::owns, name)) names.remove(name);

        // Only the target's own name has edges that the target made. An edge that starts at a provided name belongs to a
        // real plugin of that name, which stays loaded.
        var touched = new LinkedHashSet<>(own);
        var edges = 0;
        if (graph.nodes().contains(ownName) && !suppliedByAnother(target.meta(), target::owns, ownName)) {
            for (var successor : List.copyOf(graph.successors(ownName))) {
                graph.removeEdge(ownName, successor);
                touched.add(successor);
                edges++;
            }
        }
        var nodes = 0;
        for (var name : touched) {
            if (graph.nodes().contains(name) && graph.degree(name) == 0 && !names.contains(name)) {
                graph.removeNode(name);
                nodes++;
            }
        }
        run.count(MessageKey.CLEAN_DEPENDENCY_NODES, edges + nodes);
    }

    private boolean suppliedByAnother(io.papermc.paper.plugin.configuration.PluginMeta own, java.util.function.Predicate<Plugin> isTarget, String name) {
        for (var other : loaded.get()) {
            if (isTarget.test(other) || other.getPluginMeta() == own) continue;
            var meta = other.getPluginMeta();
            if (meta.getName().equals(name) || meta.getProvidedPlugins().contains(name)) return true;
        }
        return false;
    }
}
