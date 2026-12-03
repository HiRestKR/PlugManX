package kr.hirest.plugman.paper.inspect;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.configuration.PaperPluginMeta;
import io.papermc.paper.plugin.provider.configuration.type.DependencyConfiguration;
import kr.hirest.plugman.core.model.PluginId;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The names a plugin depends on and loads before, by the one rule that the descriptor of a jar and the list of loaded
 * plugins share: both must give the same sets for the same plugin, or an unchanged jar looks changed. Blank names are
 * skipped. Pure; any thread.
 *
 * <p>plugin.yml: {@code depend} is required, {@code softdepend} optional, {@code loadbefore} the plugins that load after it.
 *
 * <p>Paper, both sections {@code server} and {@code bootstrap}: a required entry is required, whatever its load order.
 * Otherwise an entry that only asks to be loaded after the plugin and does not join its classes is a load order and no
 * dependency (only in {@code loadBefore}); in the server section an optional entry with no load order is presence only and
 * is in no set; any other optional entry is optional. Every entry with {@code load: AFTER} is in {@code loadBefore}, so the
 * graph can see that a required dependency of that kind contradicts itself.
 *
 * @param required   plugins that must be loaded
 * @param optional   plugins that are used when they are there
 * @param loadBefore plugins that must load after this one
 */
public record DependencyNames(Set<PluginId> required, Set<PluginId> optional, Set<PluginId> loadBefore) {
    /**
     * @param meta the parsed descriptor of a jar or the meta of a loaded plugin
     */
    public static DependencyNames of(PluginMeta meta) {
        var required = new LinkedHashSet<PluginId>();
        var optional = new LinkedHashSet<PluginId>();
        var loadBefore = new LinkedHashSet<PluginId>();
        if (meta instanceof PaperPluginMeta paper) {
            paper.getServerDependencies().forEach((name, dependency) -> entry(name, dependency, true, required, optional, loadBefore));
            paper.getBootstrapDependencies().forEach((name, dependency) -> entry(name, dependency, false, required, optional, loadBefore));
        } else {
            add(required, meta.getPluginDependencies());
            add(optional, meta.getPluginSoftDependencies());
            add(loadBefore, meta.getLoadBeforePlugins());
        }
        optional.removeAll(required);
        return new DependencyNames(required, optional, loadBefore);
    }

    private static void entry(String name, DependencyConfiguration dependency, boolean server, Set<PluginId> required,
                              Set<PluginId> optional, Set<PluginId> loadBefore) {
        if (name.isBlank()) return;
        var id = new PluginId(name);
        var after = dependency.load() == DependencyConfiguration.LoadOrder.AFTER;
        if (after) loadBefore.add(id);
        if (dependency.required()) {
            required.add(id);
        } else if (after && !dependency.joinClasspath()) {
            return;
        } else if (!server || after || dependency.load() == DependencyConfiguration.LoadOrder.BEFORE) {
            optional.add(id);
        }
    }

    private static void add(Set<PluginId> ids, Collection<String> names) {
        for (var name : names) {
            if (!name.isBlank()) ids.add(new PluginId(name));
        }
    }
}
