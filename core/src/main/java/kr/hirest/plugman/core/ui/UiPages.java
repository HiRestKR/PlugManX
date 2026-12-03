package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CommandEnv;

/**
 * The screens, by what they show.
 */
record UiPages(ListPage list, DetailPage detail, PlanPage plan, ResultPage result) {
    static UiPages of(CommandEnv env, UiDesk desk) {
        return new UiPages(new ListPage(env, desk), new DetailPage(env, desk), new PlanPage(env, desk), new ResultPage(env, desk));
    }
}
