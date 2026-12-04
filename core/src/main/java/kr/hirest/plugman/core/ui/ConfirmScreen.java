package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.util.Copies;
import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * The plan of an operation, before it runs. {@code no} also answers the escape key.
 */
public record ConfirmScreen(long serial, Component title, List<Component> body, UiButton yes, UiButton no) implements Screen {
    public ConfirmScreen {
        body = UiText.readable(Copies.list(body, "body"));
    }

    @Override
    public List<UiButton> buttons() {
        return List.of(yes, no);
    }
}
