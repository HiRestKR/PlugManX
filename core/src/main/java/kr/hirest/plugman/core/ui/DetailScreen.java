package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.util.Copies;
import net.kyori.adventure.text.Component;

import java.util.List;

/**
 * One plugin and what can be done with it. The grid is never empty.
 */
public record DetailScreen(long serial, Component title, List<Component> body, List<UiToggle> toggles, List<UiButton> grid,
                           UiButton exit) implements Screen {
    public DetailScreen {
        body = UiText.readable(Copies.list(body, "body"));
        toggles = Copies.list(toggles, "toggles");
        grid = Copies.list(grid, "grid");
    }

    @Override
    public List<UiButton> buttons() {
        return Screen.with(grid, exit);
    }
}
