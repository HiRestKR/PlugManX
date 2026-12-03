package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;

/**
 * What a button does: strings, numbers and plans only. Plugins are named, and looked up again at the click.
 */
public sealed interface UiAction {
    /**
     * The list, at the page and with the search that were seen last.
     */
    record ToList() implements UiAction {
    }

    record Page(int page) implements UiAction {
    }

    record Search() implements UiAction {
    }

    record Detail(String plugin) implements UiAction {
    }

    /**
     * Plans the operation and asks.
     */
    record Preview(Op op, String plugin) implements UiAction {
    }

    /**
     * Runs the operation if a fresh plan is the one that was shown.
     */
    record Execute(Plan shown) implements UiAction {
    }

    record LastResult(String plugin) implements UiAction {
    }

    /**
     * Shows the result again with what is known now; without a report, the same screen.
     *
     * @param file how the report is named on the screen
     */
    record Result(String report, String file) implements UiAction {
    }

    record Close() implements UiAction {
    }

    /**
     * Closes while an operation of the player runs: the result goes to the chat.
     */
    record Leave() implements UiAction {
    }
}
