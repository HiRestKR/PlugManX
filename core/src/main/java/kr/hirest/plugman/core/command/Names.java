package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Finds a plugin by what somebody typed. Any thread.
 */
final class Names {
    private static final int SUGGESTIONS = 3;

    private record Near(String name, int distance) {
    }

    private Names() {
    }

    /**
     * By name, else by a provided name; case does not matter.
     */
    static Optional<PluginInfo> find(Collection<PluginInfo> plugins, String typed) {
        return plugins.stream().filter(info -> info.id().name().equalsIgnoreCase(typed)).findFirst().or(() ->
            plugins.stream().filter(info -> info.provides().stream().anyMatch(typed::equalsIgnoreCase)).findFirst());
    }

    /**
     * The plugin, or an answer with the closest names.
     */
    static Optional<PluginInfo> require(Reply reply, Collection<PluginInfo> plugins, String typed) {
        var found = find(plugins, typed);
        if (found.isEmpty()) {
            reply.line(MessageKey.ERROR_INVALID_PLUGIN, typed);
            var near = closest(plugins.stream().map(info -> info.id().name()).toList(), typed);
            if (!near.isEmpty()) reply.line(MessageKey.ERROR_DID_YOU_MEAN, String.join(", ", near));
        }
        return found;
    }

    /**
     * At most three names that start with, contain, or differ by a few letters from what was typed, the closest first.
     */
    static List<String> closest(Collection<String> names, String typed) {
        var wanted = typed.toLowerCase(Locale.ROOT);
        var limit = Math.max(1, wanted.length() / 3);
        return names.stream().map(name -> new Near(name, distance(name.toLowerCase(Locale.ROOT), wanted)))
            .filter(near -> near.distance() <= limit || wanted.length() > 2 && near.name().toLowerCase(Locale.ROOT).contains(wanted))
            .sorted(Comparator.comparingInt(Near::distance).thenComparing(Near::name, String.CASE_INSENSITIVE_ORDER))
            .limit(SUGGESTIONS).map(Near::name).toList();
    }

    static String join(Collection<PluginId> ids) {
        return ids.stream().map(PluginId::name).collect(Collectors.joining(", "));
    }

    private static int distance(String a, String b) {
        var row = new int[b.length() + 1];
        for (var j = 0; j <= b.length(); j++) row[j] = j;
        for (var i = 1; i <= a.length(); i++) {
            var diagonal = row[0];
            row[0] = i;
            for (var j = 1; j <= b.length(); j++) {
                var change = diagonal + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
                diagonal = row[j];
                row[j] = Math.min(change, Math.min(row[j], row[j - 1]) + 1);
            }
        }
        return row[b.length()];
    }
}
