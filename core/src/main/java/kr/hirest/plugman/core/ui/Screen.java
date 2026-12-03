package kr.hirest.plugman.core.ui;

import net.kyori.adventure.text.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * A dialog screen without server types. The platform renders it and forwards clicks as serial and button index; nothing
 * in it refers to a plugin object or a player. Immutable.
 */
public sealed interface Screen permits ListScreen, DetailScreen, ConfirmScreen, ResultScreen, NoticeScreen {
    /**
     * Unique for this screen; a click is good for one serial once.
     */
    long serial();

    Component title();

    List<Component> body();

    /**
     * Every button; the place in this list is the index of its click.
     */
    List<UiButton> buttons();

    /**
     * The buttons of a grid, then the one that also answers the escape key.
     */
    static List<UiButton> with(List<UiButton> grid, UiButton exit) {
        var all = new ArrayList<>(grid);
        all.add(exit);
        return List.copyOf(all);
    }
}
