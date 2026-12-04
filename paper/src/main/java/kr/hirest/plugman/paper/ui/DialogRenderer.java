package kr.hirest.plugman.paper.ui;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import kr.hirest.plugman.core.ui.ConfirmScreen;
import kr.hirest.plugman.core.ui.DetailScreen;
import kr.hirest.plugman.core.ui.ListScreen;
import kr.hirest.plugman.core.ui.NoticeScreen;
import kr.hirest.plugman.core.ui.ResultScreen;
import kr.hirest.plugman.core.ui.Screen;
import kr.hirest.plugman.core.ui.UiButton;
import kr.hirest.plugman.core.ui.UiSearch;
import kr.hirest.plugman.core.ui.UiToggle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;

import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/**
 * Turns a screen into a dialog of the server. Every button sends {@link ClickKey}; the dialog stays until the server
 * shows the next one or closes it. Keeps nothing. Any thread; throws when the server refuses the dialog.
 */
public final class DialogRenderer {
    static final int BODY_WIDTH = 302;
    /**
     * The result holds the path of a report, which has no space to wrap at: "reports/yyyy-MM-dd/HHmmss-SSS-restart-" and
     * a plugin name of 16 characters are about 60 characters of at most 6 px each, and the label takes about 40 px more.
     */
    static final int RESULT_WIDTH = 400;
    static final int BUTTON_WIDTH = 150;
    static final int COLUMNS = 2;

    private DialogRenderer() {
    }

    public static Dialog dialog(Screen screen) {
        return Dialog.create(builder(screen));
    }

    static Consumer<RegistryBuilderFactory<Dialog, ? extends DialogRegistryEntry.Builder>> builder(Screen screen) {
        return factory -> factory.empty().base(base(screen)).type(type(screen));
    }

    private static DialogBase base(Screen screen) {
        return DialogBase.builder(screen.title()).pause(false).canCloseWithEscape(true).afterAction(DialogBase.DialogAfterAction.NONE)
            .body(body(screen)).inputs(inputs(screen)).build();
    }

    /** One text of all lines, so they stand close together. */
    private static List<DialogBody> body(Screen screen) {
        var lines = screen.body();
        var width = screen instanceof ResultScreen ? RESULT_WIDTH : BODY_WIDTH;
        return lines.isEmpty() ? List.of() : List.of(DialogBody.plainMessage(Component.join(JoinConfiguration.newlines(), lines), width));
    }

    private static List<DialogInput> inputs(Screen screen) {
        return switch (screen) {
            case ListScreen list -> List.of(search(list.search()));
            case DetailScreen detail -> detail.toggles().stream().map(DialogRenderer::toggle).toList();
            case ConfirmScreen confirm -> List.of();
            case ResultScreen result -> List.of();
            case NoticeScreen notice -> List.of();
        };
    }

    private static DialogInput search(UiSearch search) {
        return DialogInput.text(search.key(), search.label()).width(BODY_WIDTH).initial(search.initial()).maxLength(search.maxLength()).build();
    }

    private static DialogInput toggle(UiToggle toggle) {
        return DialogInput.bool(toggle.key(), toggle.label()).initial(false).build();
    }

    private static DialogType type(Screen screen) {
        return switch (screen) {
            case ListScreen list -> grid(screen, list.grid().size());
            case DetailScreen detail -> grid(screen, detail.grid().size());
            case ResultScreen result -> grid(screen, result.grid().size());
            case ConfirmScreen confirm -> DialogType.confirmation(button(screen, 0), button(screen, 1));
            case NoticeScreen notice -> DialogType.notice(button(screen, 0));
        };
    }

    /** The buttons of the grid, and the one after them at the bottom, which also answers the escape key. */
    private static DialogType grid(Screen screen, int size) {
        var actions = IntStream.range(0, size).mapToObj(index -> button(screen, index)).toList();
        return DialogType.multiAction(actions, button(screen, size), COLUMNS);
    }

    private static ActionButton button(Screen screen, int index) {
        UiButton button = screen.buttons().get(index);
        return ActionButton.create(button.label(), button.tooltip().orElse(null), BUTTON_WIDTH,
            DialogAction.customClick(ClickKey.of(screen.serial(), index), null));
    }
}
