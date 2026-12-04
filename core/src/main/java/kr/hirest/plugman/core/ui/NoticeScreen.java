package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.util.Copies;
import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * A text with one button, which also answers the escape key.
 */
public record NoticeScreen(long serial, Component title, List<Component> body, UiButton button) implements Screen {
    public NoticeScreen {
        body = UiText.readable(Copies.list(body, "body"));
    }

    @Override
    public List<UiButton> buttons() {
        return List.of(button);
    }
}
