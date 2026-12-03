package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginState;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * What the screens ask about a plugin snapshot. Any thread.
 */
final class UiPlugins {
    private UiPlugins() {
    }

    static boolean on(PluginInfo info) {
        return info.state() == PluginState.ENABLED;
    }

    static TextColor colour(PluginInfo info) {
        if (info.isProtected()) return NamedTextColor.GRAY;
        return on(info) ? NamedTextColor.GREEN : NamedTextColor.RED;
    }

    /**
     * The operations that make sense, in the order of their buttons.
     */
    static List<Op> offered(PluginInfo info) {
        if (info.isProtected()) return List.of();
        return on(info) ? List.of(Op.RELOAD, Op.UNLOAD, Op.DISABLE) : List.of(Op.UNLOAD, Op.ENABLE);
    }

    static boolean matches(PluginInfo info, String query) {
        var wanted = query.toLowerCase(Locale.ROOT);
        return Stream.concat(Stream.of(info.id().name()), info.authors().stream()).anyMatch(text -> text.toLowerCase(Locale.ROOT).contains(wanted));
    }

    /**
     * Plugins that declare a dependency on this one, by its name or a name it provides.
     */
    static List<PluginId> users(Collection<PluginInfo> plugins, PluginInfo info) {
        return plugins.stream().filter(other -> !other.id().equals(info.id()))
            .filter(other -> Stream.concat(other.required().stream(), other.optional().stream()).anyMatch(id ->
                id.equals(info.id()) || info.provides().stream().anyMatch(id.name()::equalsIgnoreCase)))
            .map(PluginInfo::id).toList();
    }
}
