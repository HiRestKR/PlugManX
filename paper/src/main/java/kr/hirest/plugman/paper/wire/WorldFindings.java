package kr.hirest.plugman.paper.wire;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.inspect.LiveFindings;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Which plugins generate a world that is loaded: taking such a plugin away needs force. A snapshot of names only, taken
 * on the main thread; any thread may read it.
 */
final class WorldFindings implements LiveFindings {
    private volatile Map<PluginId, List<FeatureFinding>> findings = Map.of();

    void refresh(Collection<Plugin> plugins, Collection<World> worlds) {
        var owners = new IdentityHashMap<ClassLoader, PluginId>();
        for (var plugin : plugins) owners.put(plugin.getClass().getClassLoader(), new PluginId(plugin.getName()));
        var used = new HashMap<PluginId, TreeSet<String>>();
        for (var world : worlds) {
            var parts = new ArrayList<>();
            parts.add(world.getGenerator());
            parts.add(world.getBiomeProvider());
            for (var part : parts) {
                var owner = part == null ? null : owners.get(part.getClass().getClassLoader());
                if (owner != null) used.computeIfAbsent(owner, key -> new TreeSet<>()).add(world.getName());
            }
        }
        var out = new HashMap<PluginId, List<FeatureFinding>>();
        used.forEach((id, names) -> out.put(id, List.of(new FeatureFinding(id, Feature.WORLD_GENERATOR, Support.FORCE_ONLY, String.join(", ", names)))));
        findings = Map.copyOf(out);
    }

    @Override
    public List<FeatureFinding> of(PluginInfo running) {
        return findings.getOrDefault(running.id(), List.of());
    }
}
