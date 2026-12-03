package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.Actor;
import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.command.Viewers;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.platform.ScreenSink;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The plugin screens: what they show and what their buttons do. The platform renders screens and forwards clicks. Every
 * click is checked again, against the session, the permissions and the plugins of now, and is always answered with a
 * screen or by closing it. Nothing here holds a player, a plugin or a class of one.
 */
public final class UiController {
    private static final Logger LOG = LoggerFactory.getLogger(UiController.class);
    private static final CompletableFuture<Void> DONE = CompletableFuture.completedFuture(null);

    private final CommandEnv env;
    private final UiDesk desk;
    private final UiPages pages;
    private final UiRuns runs;
    /**
     * Players with a click that waits for the main thread; no second one is taken meanwhile.
     */
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();

    public UiController(CommandEnv env, ScreenSink sink, Viewers viewers) {
        this.env = env;
        desk = new UiDesk(env, sink, viewers);
        pages = UiPages.of(env, desk);
        runs = new UiRuns(env, desk, pages);
    }

    /**
     * Shows the list, or that an operation of the player runs. The permission of the command was checked. Main thread.
     *
     * @return false when it could not be shown
     */
    public boolean open(UUID player) {
        if (desk.closed()) return false;
        try {
            if (desk.viewer(player).isPresent()) home(player, Optional.empty());
            return true;
        } catch (Throwable t) {
            LOG.error("Cannot open the screens", t);
            return false;
        }
    }

    /**
     * A button of a screen. Any thread; the answer comes from the main thread later. Never throws.
     *
     * @param serial of the screen
     * @param index  place in {@link Screen#buttons}
     */
    public void click(UUID player, long serial, int index, UiInputs inputs) {
        if (desk.closed() || !busy.add(player)) return;
        switch (desk.sessions().take(player, serial, index)) {
            case UiSessions.Click.Again() -> busy.remove(player);
            case UiSessions.Click.Stale() -> onMain(player, () -> {
                if (desk.viewer(player).isPresent()) home(player, Optional.of(env.messages().get(MessageKey.GUI_STALE)));
            });
            case UiSessions.Click.Fresh(var action, var token) -> onMain(player, () -> answer(player, action, token, inputs));
        }
    }

    /**
     * The player left. Any thread.
     */
    public void quit(UUID player) {
        desk.sessions().remove(player);
    }

    /**
     * Closes every screen. Operations go on; how they end goes to the chat.
     */
    public void close() {
        desk.end();
    }

    private void onMain(UUID player, Runnable job) {
        desk.later(() -> {
            busy.remove(player);
            if (!desk.closed()) job.run();
        }).whenComplete((done, error) -> {
            busy.remove(player);
            if (error != null) desk.broken(player, error);
        });
    }

    /**
     * A click that nobody answered closes the screen.
     */
    private void answer(UUID player, UiAction action, long token, UiInputs inputs) {
        var answered = DONE;
        try {
            var viewer = desk.viewer(player);
            if (viewer.isPresent()) answered = act(player, viewer.get(), action, token, inputs);
        } catch (Throwable t) {
            desk.broken(player, t);
        } finally {
            answered.whenComplete((done, error) -> {
                if (!desk.closed() && desk.sessions().at(player, token)) desk.close(player);
            });
        }
    }

    private CompletableFuture<Void> act(UUID player, Actor actor, UiAction action, long token, UiInputs inputs) {
        switch (action) {
            case UiAction.ToList() -> home(player, Optional.empty());
            case UiAction.Page(var page) ->
                pages.list().show(player, Optional.empty(), page, desk.sessions().of(player).map(UiSessions.Session::query).orElse(""));
            case UiAction.Search() -> pages.list().show(player, Optional.empty(), 0, UiText.query(inputs.query()));
            case UiAction.Detail(var plugin) -> {
                return detail(player, plugin, token, Optional.empty());
            }
            case UiAction.Preview(var op, var plugin) -> {
                return preview(player, actor, op, plugin, token, inputs);
            }
            case UiAction.Execute(var shown) -> execute(player, actor, shown);
            case UiAction.LastResult(var plugin) -> {
                return lastResult(player, actor, plugin, token);
            }
            case UiAction.Result(var report, var file) -> {
                return result(player, token, report, file);
            }
            case UiAction.Close() -> desk.close(player);
            case UiAction.Leave() -> {
                desk.close(player);
                if (runs.of(player).isPresent()) actor.send(env.messages().line(MessageKey.GUI_RUNNING_TO_CHAT));
            }
        }
        return DONE;
    }

    // ---- what the buttons do ----

    private void home(UUID player, Optional<Component> notice) {
        var run = runs.of(player);
        if (run.isPresent()) runs.screen(run.get());
        else pages.list().show(player, notice);
    }

    private void gone(UUID player, String plugin) {
        pages.list().show(player, Optional.of(env.messages().get(MessageKey.GUI_GONE, UiText.cut(plugin))));
    }

    private void forbidden(UUID player) {
        pages.list().show(player, Optional.of(env.messages().get(MessageKey.ERROR_NO_PERMISSION)));
    }

    private CompletableFuture<Void> detail(UUID player, String plugin, long token, Optional<MessageKey> notice) {
        var info = pages.detail().find(plugin);
        if (info.isEmpty()) {
            gone(player, plugin);
            return DONE;
        }
        return desk.later(player, token, env.reports().byPlugin(info.get().id(), 1), (actor, found) ->
            pages.detail().find(plugin).ifPresentOrElse(now -> pages.detail().show(player, actor, now, found.stream().findFirst(), notice),
                () -> gone(player, plugin)));
    }

    private CompletableFuture<Void> preview(UUID player, Actor actor, Op op, String plugin, long token, UiInputs inputs) {
        var info = pages.detail().find(plugin);
        if (info.isEmpty()) {
            gone(player, plugin);
        } else if (!UiDesk.may(actor, op, false)) {
            forbidden(player);
        } else if (!UiPlugins.offered(info.get()).contains(op)) {
            return detail(player, plugin, token, Optional.of(MessageKey.GUI_STALE));
        } else {
            var serial = pages.plan().planning(player, plugin);
            var plan = pages.plan().plan(op, info.get().id(), op == Op.RELOAD && inputs.data(), inputs.force());
            desk.later(player, serial, plan.thenCompose(pages.plan()::draft), (now, draft) -> {
                if (pages.detail().find(plugin).isEmpty()) gone(player, plugin);
                else if (!UiDesk.may(now, op, false)) forbidden(player);
                else pages.plan().show(player, draft, plugin, Optional.empty());
            });
        }
        return DONE;
    }

    private void execute(UUID player, Actor actor, Plan shown) {
        var plugin = shown.targets().getFirst().name();
        if (pages.detail().find(plugin).isEmpty()) gone(player, plugin);
        else if (!UiDesk.may(actor, shown.op(), shown.all())) forbidden(player);
        else if (runs.of(player).isPresent()) home(player, Optional.empty());
        else runs.start(player, shown);
    }

    private CompletableFuture<Void> lastResult(UUID player, Actor actor, String plugin, long token) {
        var info = pages.detail().find(plugin);
        if (info.isEmpty()) {
            gone(player, plugin);
            return DONE;
        }
        if (!UiDesk.mayReport(actor)) {
            forbidden(player);
            return DONE;
        }
        return desk.later(player, token, env.reports().byPlugin(info.get().id(), 1), (now, found) -> {
            if (!found.isEmpty()) pages.result().show(player, found.getFirst(), found.getFirst().id());
            else pages.detail().find(plugin).ifPresentOrElse(current ->
                pages.detail().show(player, now, current, Optional.empty(), Optional.of(MessageKey.GUI_NO_RESULT)), () -> gone(player, plugin));
        });
    }

    private CompletableFuture<Void> result(UUID player, long token, String report, String file) {
        return desk.later(player, token, report.isEmpty() ? CompletableFuture.completedFuture(Optional.empty()) : env.reports().byId(report), (actor, found) -> {
            if (found.isPresent()) pages.result().show(player, found.get(), file);
            else desk.sessions().of(player).flatMap(UiSessions.Session::screen).filter(ResultScreen.class::isInstance).map(ResultScreen.class::cast)
                .ifPresent(screen -> pages.result().again(player, screen));
        });
    }
}
