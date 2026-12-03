package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.report.Report;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * One plugin, with the operations the player may run on it. Main thread.
 */
final class DetailPage {
    private static final JoinConfiguration COMMA = JoinConfiguration.separator(Component.text(", "));

    private final CommandEnv env;
    private final UiDesk desk;

    DetailPage(CommandEnv env, UiDesk desk) {
        this.env = env;
        this.desk = desk;
    }

    /**
     * @param last the report that stands behind the last line
     */
    void show(UUID player, Actor actor, PluginInfo info, Optional<Report> last, Optional<MessageKey> notice) {
        var messages = env.messages();
        var ops = UiPlugins.offered(info).stream().filter(op -> UiDesk.may(actor, op, false)).toList();
        var name = info.id().name();
        var body = new ArrayList<Component>();
        notice.ifPresent(key -> body.add(messages.get(key)));
        if (info.isProtected()) body.add(messages.get(MessageKey.GUI_DETAIL_PROTECTED));
        body.addAll(facts(info));
        last.ifPresent(report -> body.add(messages.get(MessageKey.GUI_DETAIL_LAST_RESULT, summary(report))));
        var toggles = new ArrayList<UiToggle>();
        if (ops.contains(Op.RELOAD)) toggles.add(new UiToggle(UiToggle.DATA, messages.get(MessageKey.GUI_OPT_DATA)));
        if (!ops.isEmpty()) toggles.add(new UiToggle(UiToggle.FORCE, messages.get(MessageKey.GUI_OPT_FORCE)));
        var grid = new ArrayList<UiButton>();
        for (var op : ops) grid.add(UiButton.of(messages.get(label(op)), new UiAction.Preview(op, name)));
        if (UiDesk.mayReport(actor)) grid.add(UiButton.of(messages.get(MessageKey.GUI_LAST_RESULT), new UiAction.LastResult(name)));
        // never empty
        if (ops.isEmpty()) grid.add(UiButton.of(messages.get(MessageKey.GUI_REFRESH), new UiAction.Detail(name)));
        desk.show(player, serial -> new DetailScreen(serial, messages.get(MessageKey.GUI_DETAIL_TITLE, UiText.cut(name)), body, toggles, grid,
            UiButton.of(messages.get(MessageKey.GUI_BACK), new UiAction.ToList())));
    }

    private List<Component> facts(PluginInfo info) {
        var messages = env.messages();
        var lines = new ArrayList<Component>();
        Component status = messages.name(info.state());
        if (info.isProtected()) status = Component.join(COMMA, status, messages.get(MessageKey.STATUS_PROTECTED));
        lines.add(messages.get(MessageKey.INFO_STATUS, status));
        add(lines, MessageKey.INFO_VERSION, info.version());
        lines.add(messages.get(MessageKey.INFO_KIND, messages.name(info.kind())));
        add(lines, MessageKey.INFO_AUTHORS, String.join(", ", info.authors()));
        add(lines, MessageKey.INFO_DEPENDS, UiText.names(info.required()));
        add(lines, MessageKey.INFO_SOFTDEPENDS, UiText.names(info.optional()));
        add(lines, MessageKey.INFO_USED_BY, UiText.names(UiPlugins.users(List.copyOf(env.platform().plugins()), info)));
        var jar = env.jarLine(info.jar());
        add(lines, jar.key(), jar.text());
        return lines;
    }

    private void add(List<Component> lines, MessageKey key, String value) {
        if (!value.isBlank()) lines.add(env.messages().get(key, UiText.cut(value)));
    }

    private Component summary(Report report) {
        var result = report.result();
        var state = result.rolledBack() ? MessageKey.REPORT_ROLLED_BACK : result.success() ? MessageKey.REPORT_SUCCESS : MessageKey.REPORT_FAILURE;
        return Component.join(COMMA, env.messages().name(result.op()), env.messages().get(state));
    }

    private static MessageKey label(Op op) {
        return switch (op) {
            case RELOAD, RESTART, LOAD -> MessageKey.GUI_RELOAD;
            case UNLOAD -> MessageKey.GUI_UNLOAD;
            case ENABLE -> MessageKey.GUI_ENABLE;
            case DISABLE -> MessageKey.GUI_DISABLE;
        };
    }

    Optional<PluginInfo> find(String name) {
        return env.platform().plugin(new PluginId(name));
    }
}
