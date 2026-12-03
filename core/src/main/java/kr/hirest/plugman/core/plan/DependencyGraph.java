package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.Link;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Who needs whom among the listed plugins. Pure and immutable: built from one snapshot of the plugin list, in server
 * order, plus the link reports known so far. Any thread, no I/O.
 *
 * <p>Edges are used in two ways. {@link #usersOf} and {@link #joins} decide who is taken along with a target and look at
 * required, optional and link edges only. {@link #order} also honours {@code loadBefore}, which never pulls a plugin in.
 * Every name is resolved to one plugin: a real plugin name wins over a provided alias, and among providers of the same
 * alias the earlier one in the snapshot wins. Names that no plugin answers to, and a plugin's own name, are ignored.
 */
public final class DependencyGraph {
    /**
     * How one running plugin uses another.
     */
    public record Use(PluginId user, boolean required, boolean optional, Optional<Link> link) {
        public Use {
            Objects.requireNonNull(user, "user");
            Objects.requireNonNull(link, "link");
        }

        public boolean declared() {
            return required || optional;
        }

        public boolean linked() {
            return link.isPresent();
        }

        public boolean exact() {
            return link.map(Link::exact).orElse(false);
        }

        /**
         * Cannot run without the target, or runs classes of it: declared with a link, or undeclared with an exact one.
         * Undeclared package-level evidence is a risk only (K17).
         */
        public boolean hard() {
            return required || (optional && linked()) || exact();
        }
    }

    private final List<PluginInfo> plugins;
    private final Map<PluginId, Integer> index = new HashMap<>();
    private final Map<PluginId, PluginInfo> infos = new HashMap<>();
    private final Map<String, PluginId> names = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> required = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> optional = new HashMap<>();
    private final Map<PluginId, Map<PluginId, Link>> links;
    private final Map<PluginId, Set<PluginId>> declared = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> needs = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> orderDeclared = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> orderRequired = new HashMap<>();
    private final Map<PluginId, Set<PluginId>> cycleNeeds = new HashMap<>();

    private DependencyGraph(List<PluginInfo> plugins, Map<PluginId, Map<PluginId, Link>> links) {
        this.plugins = List.copyOf(plugins);
        this.links = links;
        for (var plugin : this.plugins) {
            index.putIfAbsent(plugin.id(), index.size());
            infos.putIfAbsent(plugin.id(), plugin);
            names.putIfAbsent(key(plugin.id().name()), plugin.id());
        }
        for (var plugin : this.plugins) plugin.provides().forEach(alias -> names.putIfAbsent(key(alias), plugin.id()));
        for (var plugin : this.plugins) {
            var id = plugin.id();
            required.put(id, resolveAll(plugin.required(), id));
            optional.put(id, resolveAll(plugin.optional(), id));
            var set = new LinkedHashSet<PluginId>(required.get(id));
            set.addAll(optional.get(id));
            declared.put(id, set);
            needs.put(id, new LinkedHashSet<>(set));
        }
        links.forEach((target, users) -> users.keySet().forEach(user -> {
            if (!user.equals(target) && needs.containsKey(user) && index.containsKey(target)) needs.get(user).add(target);
        }));
        for (var plugin : this.plugins) {
            orderDeclared.put(plugin.id(), new LinkedHashSet<>(declared.get(plugin.id())));
            orderRequired.put(plugin.id(), new LinkedHashSet<>(required.get(plugin.id())));
        }
        // "loads before" against what a plugin needs: it beats an optional or linked edge, but never a required one, direct or
        // through others, because a required plugin has to be loaded when the dependent loads
        var reverse = new ArrayList<Map.Entry<PluginId, PluginId>>();
        var winning = new HashSet<Map.Entry<PluginId, PluginId>>();
        for (var plugin : this.plugins) {
            var id = plugin.id();
            var needed = requiredClosure(id);
            for (var later : resolveAll(plugin.loadBefore(), id)) {
                var edge = Map.entry(later, id);
                reverse.add(edge);
                if (needed.contains(later)) {
                    winning.add(edge);
                } else {
                    needs.get(id).remove(later);
                    orderDeclared.get(id).remove(later);
                }
            }
        }
        needs.forEach((id, set) -> cycleNeeds.put(id, new LinkedHashSet<>(set)));
        for (var edge : reverse) {
            cycleNeeds.get(edge.getKey()).add(edge.getValue());
            if (!winning.contains(edge)) needs.get(edge.getKey()).add(edge.getValue());
        }
    }

    /** Everything that {@code id} needs through required edges, one hop or more. */
    private Set<PluginId> requiredClosure(PluginId id) {
        var seen = new LinkedHashSet<PluginId>();
        Deque<PluginId> queue = new ArrayDeque<>(required.get(id));
        while (!queue.isEmpty()) {
            var next = queue.poll();
            if (seen.add(next)) queue.addAll(required.getOrDefault(next, Set.of()));
        }
        return seen;
    }

    /**
     * @param plugins one snapshot of the plugin list, in server order
     */
    public static DependencyGraph of(List<PluginInfo> plugins) {
        return new DependencyGraph(plugins, Map.of());
    }

    /**
     * The same graph with link reports added: target, then its direct users. Reports of the same target are replaced.
     */
    public DependencyGraph withLinks(Map<PluginId, Map<PluginId, Link>> usersByTarget) {
        var merged = new LinkedHashMap<>(links);
        usersByTarget.forEach((target, users) -> merged.put(target, Map.copyOf(users)));
        return new DependencyGraph(plugins, merged);
    }

    public List<PluginInfo> plugins() {
        return plugins;
    }

    public Optional<PluginInfo> info(PluginId id) {
        return Optional.ofNullable(infos.get(id));
    }

    /**
     * Position in the snapshot, or -1.
     */
    public int index(PluginId id) {
        return index.getOrDefault(id, -1);
    }

    /**
     * The plugin that a dependency name stands for: a real name, or an alias that a plugin provides.
     */
    public Optional<PluginId> resolve(PluginId name) {
        return Optional.ofNullable(names.get(key(name.name())));
    }

    /**
     * Whether {@code from} requires {@code to}, directly or through other plugins.
     */
    boolean requires(PluginId from, PluginId to) {
        var seen = new HashSet<PluginId>();
        Deque<PluginId> queue = new ArrayDeque<>(List.of(from));
        while (!queue.isEmpty()) {
            for (var next : required.getOrDefault(queue.poll(), Set.of())) {
                if (next.equals(to)) return true;
                if (seen.add(next)) queue.add(next);
            }
        }
        return false;
    }

    /**
     * Enabled plugins that use the target by declaration or by link, in server order. Disabled plugins and the target
     * itself are never users.
     */
    public List<Use> usersOf(PluginId target) {
        if (!index.containsKey(target)) return List.of();
        var reported = links.getOrDefault(target, Map.of());
        var uses = new ArrayList<Use>();
        for (var plugin : plugins) {
            var user = plugin.id();
            if (plugin.state() != PluginState.ENABLED || user.equals(target)) continue;
            var link = Optional.ofNullable(reported.get(user));
            var needsRequired = required.get(user).contains(target);
            var needsOptional = optional.get(user).contains(target);
            if (needsRequired || needsOptional || link.isPresent()) uses.add(new Use(user, needsRequired, needsOptional, link));
        }
        return List.copyOf(uses);
    }

    /**
     * Whether a user is taken along with its target. The same rule at every hop.
     *
     * <ul>
     *   <li>OFF: nobody.
     *   <li>REQUIRED_ONLY: required dependents.
     *   <li>LINKED: required dependents, declared soft dependents with a link, undeclared users whose link is exact.
     *   <li>ALL: every declared dependent and every undeclared user whose link is exact (K17); the others are a risk only.
     * </ul>
     */
    public static boolean joins(Use use, DependentsMode mode) {
        return switch (mode) {
            case OFF -> false;
            case REQUIRED_ONLY -> use.required();
            case LINKED -> use.required() || (use.optional() && use.linked()) || use.exact();
            case ALL -> use.declared() || use.exact();
        };
    }

    /**
     * The members, needed plugins first. Plugins that need each other form one block, where required edges count before
     * optional ones and those before the rest ({@link NeedsOrder}). Ties go to the smaller server position. Only edges between the members count. Unknown ids are dropped.
     */
    public List<PluginId> order(Collection<PluginId> members) {
        return new NeedsOrder(List.of(needs, orderDeclared, orderRequired), this::byIndex).run(sorted(members));
    }

    /**
     * One shortest cycle for every block of plugins that need each other, as a path that ends where it starts, for example
     * {@code [A, B, A]}. The path starts at the member with the smallest server position.
     */
    public List<List<PluginId>> cycles(Collection<PluginId> members) {
        var nodes = sorted(members);
        var inside = new HashSet<>(nodes);
        var paths = new ArrayList<List<PluginId>>();
        for (var block : new StrongComponents(nodes, cycleNeeds, this::byIndex).run()) {
            if (block.size() < 2) continue;
            paths.add(cyclePath(block.get(0), new HashSet<>(block), inside));
        }
        return List.copyOf(paths);
    }

    /**
     * Groups of members that are connected by any edge, each in {@link #order}; the groups are ordered by their first plugin.
     */
    public List<List<PluginId>> components(Collection<PluginId> members) {
        var ordered = order(members);
        var inside = new HashSet<>(ordered);
        var neighbours = new HashMap<PluginId, Set<PluginId>>();
        for (var id : ordered) neighbours.put(id, new HashSet<>());
        for (var id : ordered) {
            for (var needed : needs.get(id)) {
                if (!inside.contains(needed)) continue;
                neighbours.get(id).add(needed);
                neighbours.get(needed).add(id);
            }
        }
        var group = new HashMap<PluginId, Integer>();
        var groups = 0;
        for (var start : ordered) {
            if (group.containsKey(start)) continue;
            Deque<PluginId> queue = new ArrayDeque<>(List.of(start));
            group.put(start, groups);
            while (!queue.isEmpty()) {
                for (var next : neighbours.get(queue.poll())) if (group.putIfAbsent(next, groups) == null) queue.add(next);
            }
            groups++;
        }
        var result = new ArrayList<List<PluginId>>();
        for (var i = 0; i < groups; i++) result.add(new ArrayList<>());
        for (var id : ordered) result.get(group.get(id)).add(id);
        return result.stream().<List<PluginId>>map(List::copyOf).toList();
    }

    private List<PluginId> cyclePath(PluginId start, Set<PluginId> block, Set<PluginId> inside) {
        var came = new LinkedHashMap<PluginId, PluginId>();
        Deque<PluginId> queue = new ArrayDeque<>(List.of(start));
        came.put(start, null);
        while (!queue.isEmpty()) {
            var current = queue.poll();
            for (var next : cycleNeeds.get(current).stream().filter(inside::contains).filter(block::contains).sorted(this::byIndex).toList()) {
                if (next.equals(start)) return pathTo(current, came, start);
                if (!came.containsKey(next)) {
                    came.put(next, current);
                    queue.add(next);
                }
            }
        }
        throw new IllegalStateException("block without a cycle: " + block);
    }

    private static List<PluginId> pathTo(PluginId end, Map<PluginId, PluginId> came, PluginId start) {
        var path = new ArrayList<PluginId>();
        for (var at = end; at != null; at = came.get(at)) path.add(0, at);
        path.add(start);
        return List.copyOf(path);
    }

    private int byIndex(PluginId a, PluginId b) {
        return Integer.compare(index(a), index(b));
    }

    private List<PluginId> sorted(Collection<PluginId> members) {
        return members.stream().filter(index::containsKey).distinct().sorted(this::byIndex).toList();
    }

    private Set<PluginId> resolveAll(Collection<PluginId> declared, PluginId self) {
        var resolved = new LinkedHashSet<PluginId>();
        for (var name : declared) resolve(name).filter(id -> !id.equals(self)).ifPresent(resolved::add);
        return resolved;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
