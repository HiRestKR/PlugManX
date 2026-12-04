package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.bootstrap.PluginBootstrapContextImpl;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.JarDescriptor;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * How far a load has come. The activator fills it; after a failure the engine reads it and undoes what is there. Lives
 * for one load: it holds the new instance and server objects strongly. Main thread.
 */
final class LoadProgress {
    private final JarDescriptor descriptor;
    private PaperPreparedJar.Contents contents;
    private boolean touched;
    private LoadCommands.Session commands;
    private PluginBootstrapContextImpl context;
    private Plugin plugin;
    private TargetRef target;
    private Object tableBefore;
    private final Marked permissionsBefore = new Marked();
    private final Set<Object> enabledBefore = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Marked recipesBefore = new Marked();
    private Set<Object> peers = Set.of();
    private List<Permission> begunPermissions = List.of();
    private List<Object> begunRecipes = List.of();
    private boolean begunMixed;
    private boolean paused;
    private final List<FeatureFinding> notApplied = new ArrayList<>();
    private final List<CleanCount> displaced = new ArrayList<>();

    LoadProgress(JarDescriptor descriptor, PaperPreparedJar.Contents contents) {
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.contents = Objects.requireNonNull(contents, "contents");
    }

    PluginId id() {
        return descriptor.id();
    }

    /** What the plugin needs to be there, by its descriptor. */
    Set<PluginId> required() {
        return descriptor.required();
    }

    /** The other names it answers to. */
    Set<String> provides() {
        return descriptor.provides();
    }

    PaperPreparedJar.Contents contents() {
        return contents;
    }

    void contents(PaperPreparedJar.Contents built) {
        contents = built;
    }

    /**
     * False while only questions were asked. Then a failure must not clean anything: the server may hold another plugin
     * of this name, and steps that go by name or namespace would hit that one.
     */
    boolean touched() {
        return touched;
    }

    void touch() {
        touched = true;
    }

    /** The command session, or null before the marks were taken. */
    LoadCommands.Session commands() {
        return commands;
    }

    void commands(LoadCommands.Session session) {
        commands = session;
    }

    /** The bootstrap context, or null. */
    PluginBootstrapContextImpl context() {
        return context;
    }

    void context(PluginBootstrapContextImpl made) {
        context = made;
    }

    /** The instance, or null when its constructor has not finished. */
    Plugin plugin() {
        return plugin;
    }

    void plugin(Plugin made) {
        plugin = made;
    }

    /** The target as far as it exists now; the same object from the moment the instance exists. */
    TargetRef target(LoaderFinder finder) {
        if (target != null && target.plugin() != null) return target;
        var providers = contents.providers();
        target = new TargetRef(contents.meta(), plugin, finder.find(contents.meta(), plugin, providers == null ? null : providers.loader()));
        return target;
    }

    /**
     * @param table identity of the recipe table
     */
    void mark(Collection<Permission> permissions, Collection<?> recipes, Object table, Collection<Plugin> enabled) {
        tableBefore = table;
        enabledBefore.addAll(enabled);
        permissionsBefore.take(permissions);
        recipesBefore.take(recipes);
    }

    /**
     * The objects of a table at the marks. The tables hold thousands, and only a load that failed asks about them, so
     * they are kept as they were read and the identity set is made at the first question.
     */
    private static final class Marked {
        private Object[] items = new Object[0];
        private Set<Object> set;

        void take(Collection<?> table) {
            items = table.toArray();
            set = null;
        }

        void clear() {
            items = new Object[0];
            set = null;
        }

        boolean contains(Object held) {
            return set().contains(held);
        }

        void remove(Object held) {
            set().remove(held);
        }

        private Set<Object> set() {
            if (set == null) {
                set = Collections.newSetFromMap(new IdentityHashMap<>(items.length));
                Collections.addAll(set, items);
            }
            return set;
        }
    }

    /** The instances that were begun before this plugin, by identity: they count as dependencies in the first phase. */
    void peers(Set<Object> begun) {
        peers = begun;
    }

    boolean peer(Plugin other) {
        return peers.contains(other);
    }

    /**
     * End of the first phase: what appeared since the marks is this plugin's own and stays so, unless it cannot be told
     * from what others registered.
     */
    void pause(Collection<Permission> permissions, Collection<?> recipes, Object table, Collection<Plugin> enabled) {
        var others = othersEnabled(enabled);
        begunMixed = others || recipesReplaced(table, recipes);
        if (!others) begunPermissions = newPermissions(permissions);
        if (!begunMixed) begunRecipes = newRecipes(recipes);
        peers = Set.of();
        paused = true;
    }

    /** Start of the second phase: the marks again, without what the first one added. */
    void resume(Collection<Permission> permissions, Collection<?> recipes, Object table, Collection<Plugin> enabled) {
        enabledBefore.clear();
        permissionsBefore.clear();
        recipesBefore.clear();
        mark(permissions, recipes, table, enabled);
        begunPermissions.forEach(permissionsBefore::remove);
        begunRecipes.forEach(recipesBefore::remove);
        paused = false;
    }

    /** What the first phase of a load in two registered. */
    List<Permission> begunPermissions() {
        return begunPermissions;
    }

    List<Object> begunRecipes() {
        return begunRecipes;
    }

    /** True when the first phase was mixed with what others registered, so something of it may stay. */
    boolean begunMixed() {
        return begunMixed;
    }

    /**
     * True when the load enabled another plugin: then what appeared since the marks is not this plugin's alone, and
     * nothing of it may be taken back (06 A29).
     */
    boolean othersEnabled(Collection<Plugin> now) {
        if (paused) return false;
        for (var enabled : now) if (enabled != plugin && !enabledBefore.contains(enabled)) return true;
        return false;
    }

    /**
     * True when the load made the server read its data again: the table is another one, or more than half of the holders
     * are new. What appeared since the marks is then everybody's.
     */
    boolean recipesReplaced(Object table, Collection<?> now) {
        return !paused && (table != tableBefore || newRecipes(now).size() * 2 > now.size());
    }

    /** Permissions that are registered now and were not at the marks: what a failed load has to take back (06 A3). */
    List<Permission> newPermissions(Collection<Permission> now) {
        if (paused) return begunPermissions;
        return now.stream().filter(held -> !permissionsBefore.contains(held)).toList();
    }

    /** Recipe holders that are there now and were not at the marks. */
    List<Object> newRecipes(Collection<?> now) {
        if (paused) return begunRecipes;
        return now.stream().filter(held -> !recipesBefore.contains(held)).map(Object.class::cast).toList();
    }

    /** What the bootstrapper registered that this load did not bring into effect. */
    List<FeatureFinding> notApplied() {
        return notApplied;
    }

    List<CleanCount> displaced() {
        return displaced;
    }
}
