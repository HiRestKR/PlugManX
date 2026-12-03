package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.platform.JarDescriptor;
import kr.hirest.plugman.core.platform.Link;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The graph that the load order is made from: members that load are described by their new descriptor. The link reports
 * are about the running classes, so a link at a member with a changed descriptor is left out when the target now requires
 * the user, directly or through others. Pure, any thread.
 */
final class LoadGraph {
    private LoadGraph() {
    }

    /**
     * @param loading the descriptors of the members that load
     */
    static DependencyGraph of(List<PluginInfo> plugins, Map<PluginId, JarDescriptor> loading, Map<PluginId, Map<PluginId, Link>> links) {
        var list = new ArrayList<PluginInfo>();
        var changed = new HashSet<PluginId>();
        for (var info : plugins) {
            var d = loading.get(info.id());
            list.add(d == null ? info : new PluginInfo(info.id(), info.version(), info.kind(), info.state(), info.isProtected(),
                info.authors(), info.description(), info.jar(), d.required(), d.optional(), d.loadBefore(), d.provides(), info.commands()));
            if (d != null && differs(info, d)) changed.add(info.id());
        }
        var declared = DependencyGraph.of(list);
        return declared.withLinks(current(declared, changed, links));
    }

    private static boolean differs(PluginInfo info, JarDescriptor d) {
        return !info.version().equals(d.version()) || !info.required().equals(d.required()) || !info.optional().equals(d.optional());
    }

    private static Map<PluginId, Map<PluginId, Link>> current(DependencyGraph declared, Set<PluginId> changed,
                                                             Map<PluginId, Map<PluginId, Link>> links) {
        var kept = new LinkedHashMap<PluginId, Map<PluginId, Link>>();
        links.forEach((target, users) -> {
            var left = new HashMap<>(users);
            left.keySet().removeIf(user -> (changed.contains(user) || changed.contains(target)) && declared.requires(target, user));
            kept.put(target, left);
        });
        return kept;
    }
}
