package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.util.Copies;
import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * How an operation ended. The grid is never empty.
 */
public record ResultScreen(long serial, Component title, List<Component> body, List<UiButton> grid, UiButton exit) implements Screen {
    public ResultScreen {
        body = UiText.readable(Copies.list(body, "body"));
        grid = Copies.list(grid, "grid");
    }

    @Override
    public List<UiButton> buttons() {
        return Screen.with(grid, exit);
    }
}
