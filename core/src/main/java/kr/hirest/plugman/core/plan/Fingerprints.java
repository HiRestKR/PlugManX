package kr.hirest.plugman.core.plan;

import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The plan fingerprint: SHA-256 over the members (name, version, state, running path, chosen file name, size, mtime), the
 * names and states of all plugins, and the config generation. The folder of the chosen jar is left out (K11). Pure.
 */
final class Fingerprints {
    private Fingerprints() {
    }

    static String compute(List<PluginInfo> plugins, List<PluginId> members, Map<PluginId, JarStamp> chosen, long generation) {
        var byId = new HashMap<PluginId, PluginInfo>();
        plugins.forEach(plugin -> byId.putIfAbsent(plugin.id(), plugin));
        var text = new StringBuilder();
        for (var id : members) {
            var plugin = byId.get(id);
            var stamp = chosen.get(id);
            text.append(key(id)).append('|').append(plugin == null ? "-" : plugin.version()).append('|')
                .append(plugin == null ? "NOT_LOADED" : plugin.state()).append('|').append(plugin == null ? "" : plugin.jar())
                .append('|').append(stamp == null ? "-|-1|-1" : stamp.text()).append('\n');
        }
        var everything = plugins.stream().map(plugin -> key(plugin.id()) + "=" + plugin.state()).sorted().collect(Collectors.joining("\n"));
        return Hashes.sha256(text + "#" + Hashes.sha256(everything) + "#" + generation);
    }

    private static String key(PluginId id) {
        return id.name().toLowerCase(Locale.ROOT);
    }
}
