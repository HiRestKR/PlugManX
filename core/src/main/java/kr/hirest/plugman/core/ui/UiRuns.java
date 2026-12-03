package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CommandEnv;
import kr.hirest.plugman.core.command.ResultLines;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.report.ReportRef;
import kr.hirest.plugman.core.wire.Launcher;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The operations that were started from screens, one per player at a time. The end goes to the screen that says the
 * operation runs, or to the chat when the player left that screen, and always to the console. Main thread unless said
 * otherwise.
 */
final class UiRuns {
    private static final Logger LOG = LoggerFactory.getLogger(UiRuns.class);
    /**
     * The result is not held back longer than this for its report.
     */
    static final Duration REPORT_WAIT = Duration.ofSeconds(3);

    private final CommandEnv env;
    private final UiDesk desk;
    private final UiPages pages;
    private final ResultLines lines;
    private final Map<UUID, UiRun> runs = new ConcurrentHashMap<>();

    UiRuns(CommandEnv env, UiDesk desk, UiPages pages) {
        this.env = env;
        this.desk = desk;
        this.pages = pages;
        lines = new ResultLines(env.messages(), env::shown);
    }

    Optional<UiRun> of(UUID player) {
        return Optional.ofNullable(runs.get(player));
    }

    /**
     * Asks for a place in the line and shows that it runs or waits.
     */
    void start(UUID player, Plan shown) {
        var run = new UiRun(player, shown, this::fresh, this::starts);
        runs.put(player, run);
        Launcher.Launch launch;
        try {
            launch = env.launcher().submit(run);
            run.ahead(launch.ahead());
            screen(run);
        } catch (Throwable t) {
            runs.remove(player, run);
            throw t;
        }
        launch.result().whenComplete((result, error) -> desk.main(() -> ended(run, result, error, launch.report())).exceptionally(problem -> {
            LOG.error("Cannot show how an operation ended", problem);
            return null;
        }));
    }

    void screen(UiRun run) {
        var messages = env.messages();
        var subject = subject(run.latest().op(), run.target());
        var text = run.waits() ? messages.get(MessageKey.OP_QUEUED, subject, run.ahead()) : messages.get(MessageKey.GUI_RUNNING_TEXT, subject);
        run.serial(desk.show(run.player(), serial -> new NoticeScreen(serial, messages.get(MessageKey.GUI_RUNNING_TITLE), List.of(text),
            UiButton.of(messages.get(MessageKey.GUI_CLOSE), new UiAction.Leave()))));
    }

    /**
     * Any thread.
     */
    private CompletableFuture<Plan> fresh(UiRun run) {
        var made = new CompletableFuture<CompletableFuture<Plan>>();
        desk.main(() -> {
            var options = run.shown().options();
            made.complete(env.platform().plugin(run.target()).isEmpty() ? CompletableFuture.completedFuture(run.refused(run.gone()))
                : pages.plan().plan(run.shown().op(), run.target(), options.data(), options.force()));
        }).whenComplete((done, error) -> {
            if (error != null) made.completeExceptionally(error);
        });
        return made.thenCompose(plan -> plan);
    }

    /**
     * Any thread.
     */
    private void starts(UiRun run) {
        console(env.messages().get(MessageKey.OP_RUNNING, subject(run.latest().op(), run.target())));
        desk.main(() -> {
            if (run.ahead() > 0 && open(run) && desk.viewer(run.player()).isPresent()) screen(run);
        }).exceptionally(error -> {
            LOG.warn("Cannot show that an operation starts", error);
            return null;
        });
    }

    private Component subject(Op op, PluginId target) {
        return Component.textOfChildren(env.messages().name(op), Component.text(" " + UiText.cut(target.name())));
    }

    /**
     * Whether the player still sees that it runs.
     */
    private boolean open(UiRun run) {
        return !desk.closed() && desk.sessions().at(run.player(), run.serial());
    }

    // ---- the end ----

    private void ended(UiRun run, Result result, Throwable error, CompletableFuture<Optional<ReportRef>> report) {
        runs.remove(run.player(), run);
        var name = run.target().name();
        if (error != null && !(error instanceof CancellationException)) {
            LOG.error("An operation broke", error);
            refused(run, env.messages().get(MessageKey.ERROR_INTERNAL, UiText.cut(String.valueOf(error))));
            return;
        }
        switch (run.decision()) {
            case RUNS -> {
                if (error == null) ran(run, result, report);
                else refused(run, env.messages().get(MessageKey.ERROR_CANCELLED));
            }
            case OPEN -> refused(run, env.messages().get(MessageKey.ERROR_CANCELLED));
            case REFUSED -> refused(run, env.messages().get(UiText.cut(run.latest().refusal().orElseThrow())));
            case GONE -> {
                var gone = env.messages().get(MessageKey.GUI_GONE, UiText.cut(name));
                answer(run, gone, player -> pages.list().show(player, Optional.of(gone)));
            }
            case NOTHING -> answer(run, env.messages().get(MessageKey.DRYRUN_NOTHING), player -> pages.plan().nothing(player, run.latest(), name));
            case REPLANNED -> replanned(run);
        }
    }

    /**
     * Nothing was done: the confirmation is asked for again, with the new plan.
     */
    private void replanned(UiRun run) {
        if (!open(run)) {
            desk.tell(run.player(), env.messages().line(MessageKey.ERROR_PLAN_STALE));
            return;
        }
        desk.later(run.player(), run.serial(), pages.plan().draft(run.latest()), (actor, draft) -> {
            if (UiDesk.may(actor, draft.plan().op(), draft.plan().all()))
                pages.plan().show(run.player(), draft, run.target().name(), Optional.of(MessageKey.GUI_REPLANNED));
            else pages.list().show(run.player(), Optional.of(env.messages().get(MessageKey.ERROR_NO_PERMISSION)));
        });
    }

    private void refused(UiRun run, Component text) {
        answer(run, text, player -> pages.plan().refused(player, text, run.target().name()));
    }

    /**
     * On the screen, or in the chat.
     */
    private void answer(UiRun run, Component chat, Consumer<UUID> screen) {
        if (open(run) && desk.viewer(run.player()).isPresent()) screen.accept(run.player());
        else desk.tell(run.player(), prefixed(chat));
    }

    private void ran(UiRun run, Result result, CompletableFuture<Optional<ReportRef>> report) {
        var plan = run.latest();
        var versions = versions(plan);
        for (var line : lines.of(plan, result, versions, "-")) console(line);
        report.thenAccept(ref -> ref.ifPresent(found -> console(reportLine(found))));
        var chat = lines.of(plan, UiText.cut(result), versions, "-");
        var told = !open(run);
        if (told) chat.forEach(line -> desk.tell(run.player(), prefixed(line)));
        soon(report).thenAccept(ref -> desk.main(() -> {
            var file = ref.map(found -> env.shown(found.text())).orElse("");
            if (open(run) && desk.viewer(run.player()).isPresent()) {
                pages.result().show(run.player(), plan, result, List.of(), file, ref.map(ReportRef::id).orElse(""));
                return;
            }
            if (!told) chat.forEach(line -> desk.tell(run.player(), prefixed(line)));
            ref.ifPresent(found -> desk.tell(run.player(), prefixed(reportLine(found))));
        }).exceptionally(error -> {
            desk.broken(run.player(), error);
            return null;
        }));
    }

    private Map<PluginId, String> versions(Plan plan) {
        try {
            return env.platform().tasks().onMain() ? pages.result().versions(plan) : Map.of();
        } catch (Throwable t) {
            LOG.warn("Cannot read the version of {}", plan.targets(), t);
            return Map.of();
        }
    }

    /**
     * The report, or nothing when it does not come soon. Any thread.
     */
    private CompletableFuture<Optional<ReportRef>> soon(CompletableFuture<Optional<ReportRef>> report) {
        var out = new CompletableFuture<Optional<ReportRef>>();
        report.whenComplete((ref, error) -> out.complete(error == null ? ref : Optional.empty()));
        if (out.isDone()) return out;
        try {
            env.platform().tasks().asyncLater(REPORT_WAIT, () -> out.complete(Optional.empty()));
        } catch (Throwable t) {
            LOG.debug("The server takes no task any more", t);
            out.complete(Optional.empty());
        }
        return out;
    }

    private Component reportLine(ReportRef ref) {
        return env.messages().get(MessageKey.OP_REPORT, env.shown(ref.text()));
    }

    private Component prefixed(Component line) {
        return Component.textOfChildren(env.messages().get(MessageKey.PREFIX), line);
    }

    /**
     * Any thread. Never throws.
     */
    private void console(Component line) {
        try {
            env.console().accept(prefixed(line));
        } catch (Throwable t) {
            LOG.warn("Cannot print a line to the console", t);
        }
    }
}
