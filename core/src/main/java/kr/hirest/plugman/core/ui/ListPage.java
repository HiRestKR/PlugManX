package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The list: 16 plugins per page, by name. Main thread.
 */
final class ListPage {
    static final int PER_PAGE = 16;

    private final CommandEnv env;
    private final UiDesk desk;

    ListPage(CommandEnv env, UiDesk desk) {
        this.env = env;
        this.desk = desk;
    }

    /**
     * At the page and with the search that were seen last.
     */
    void show(UUID player, Optional<Component> notice) {
        var session = desk.sessions().of(player);
        show(player, notice, session.map(UiSessions.Session::page).orElse(0), session.map(UiSessions.Session::query).orElse(""));
    }

    /**
     * @param wanted a page that does not exist becomes the nearest one
     */
    void show(UUID player, Optional<Component> notice, int wanted, String query) {
        var all = List.copyOf(env.platform().plugins());
        var found = all.stream().filter(info -> UiPlugins.matches(info, query))
            .sorted(Comparator.comparing(info -> info.id().name(), String.CASE_INSENSITIVE_ORDER)).toList();
        var pages = Math.max(1, (found.size() + PER_PAGE - 1) / PER_PAGE);
        var page = Math.clamp(wanted, 0, pages - 1);
        var body = body(all, found, page, pages, query);
        notice.ifPresent(line -> body.add(1, line));
        var grid = new ArrayList<UiButton>();
        grid.add(button(MessageKey.GUI_SEARCH, new UiAction.Search()));
        grid.add(button(MessageKey.GUI_REFRESH, new UiAction.ToList()));
        if (pages > 1) {
            grid.add(turn(MessageKey.GUI_PREV, page - 1, page > 0, page));
            grid.add(turn(MessageKey.GUI_NEXT, page + 1, page < pages - 1, page));
        }
        found.stream().skip((long) page * PER_PAGE).limit(PER_PAGE).forEach(info -> grid.add(plugin(all, info)));
        var search = new UiSearch(UiSearch.QUERY, env.messages().get(MessageKey.GUI_SEARCH), query, UiText.MAX_QUERY);
        desk.show(player, serial -> new ListScreen(serial, env.messages().get(MessageKey.GUI_LIST_TITLE), body, search, grid,
            button(MessageKey.GUI_CLOSE, new UiAction.Close())), page, query);
    }

    private List<Component> body(List<PluginInfo> all, List<PluginInfo> found, int page, int pages, String query) {
        var lines = new ArrayList<Component>();
        var on = all.stream().filter(UiPlugins::on).count();
        lines.add(query.isEmpty() ? env.messages().get(MessageKey.GUI_LIST_SUMMARY, all.size(), on, all.size() - on, page + 1, pages)
            : env.messages().get(MessageKey.GUI_LIST_SUMMARY_SEARCH, found.size(), all.size(), page + 1, pages));
        if (all.isEmpty()) lines.add(env.messages().get(MessageKey.GUI_LIST_EMPTY));
        else if (found.isEmpty()) lines.add(env.messages().get(MessageKey.GUI_LIST_NO_MATCH, query));
        return lines;
    }

    private UiButton button(MessageKey label, UiAction action) {
        return UiButton.of(env.messages().get(label), action);
    }

    /**
     * Where there is nothing to turn to the button stays, gray.
     */
    private UiButton turn(MessageKey label, int target, boolean possible, int page) {
        var text = env.messages().get(label);
        return UiButton.of(possible ? text : text.color(NamedTextColor.GRAY), new UiAction.Page(possible ? target : page));
    }

    private UiButton plugin(Collection<PluginInfo> all, PluginInfo info) {
        var messages = env.messages();
        var name = UiText.label(info.id().name());
        Component label = Component.text(name);
        if (info.isProtected()) label = messages.get(MessageKey.GUI_LIST_PROTECTED, name);
        else if (!UiPlugins.on(info)) label = messages.get(MessageKey.GUI_LIST_OFF, name);
        var tip = messages.get(MessageKey.GUI_LIST_TIP, UiText.cut(info.id().name()), UiText.cut(info.version()), messages.name(info.state()),
            UiPlugins.users(all, info).size());
        return new UiButton(label.color(UiPlugins.colour(info)), Optional.of(tip), new UiAction.Detail(info.id().name()));
    }
}
