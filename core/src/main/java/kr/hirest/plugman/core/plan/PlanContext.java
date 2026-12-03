package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the planner remembers of a plan so that {@link Planner#split} can cut it later: the plugins as they run (with the
 * link reports) and as they will be loaded, the plugin list it was made from, the stamps of the chosen jars, the config
 * generation.
 *
 * @param together members that must stay in one bundle even without an edge between them
 */
record PlanContext(DependencyGraph running, DependencyGraph loading, List<PluginInfo> plugins,
                   Map<PluginId, JarStamp> stamps, long generation, Set<PluginId> together) {
    /**
     * The members in groups that share no edge, neither as they run nor as they will be loaded, so no group has to wait for
     * another one when it goes down or comes up.
     */
    List<Set<PluginId>> bundles(Collection<PluginId> members) {
        var groups = new ArrayList<Set<PluginId>>();
        for (var part : loading.components(members)) groups.add(new LinkedHashSet<>(part));
        for (var part : running.components(members)) join(groups, part);
        if (!together.isEmpty()) join(groups, together);
        return List.copyOf(groups);
    }

    /**
     * Who uses a plugin as it runs now.
     */
    Set<PluginId> users(PluginId id) {
        return running.usersOf(id).stream().map(DependencyGraph.Use::user).collect(Collectors.toSet());
    }

    private static void join(List<Set<PluginId>> groups, Collection<PluginId> part) {
        var touched = groups.stream().filter(group -> part.stream().anyMatch(group::contains)).toList();
        for (var other : touched.subList(1, touched.size())) {
            touched.getFirst().addAll(other);
            groups.removeIf(group -> group == other);
        }
    }
}
