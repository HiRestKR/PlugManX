package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.util.Copies;
import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * The plugins of one page, with a search field. The grid is never empty.
 */
public record ListScreen(long serial, Component title, List<Component> body, UiSearch search, List<UiButton> grid,
                         UiButton exit) implements Screen {
    public ListScreen {
        body = UiText.readable(Copies.list(body, "body"));
        grid = Copies.list(grid, "grid");
    }

    @Override
    public List<UiButton> buttons() {
        return Screen.with(grid, exit);
    }
}
