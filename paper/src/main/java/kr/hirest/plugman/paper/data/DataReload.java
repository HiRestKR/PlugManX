package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.check.Internals;
import kr.hirest.plugman.paper.lifecycle.LifecycleHandlers;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * One reload of the server's data for {@code --data} (06 A7): packs are discovered again and the server reloads its
 * resources; then the recipes and help topics that other plugins made in code are put back. A reload that fails before
 * the new data is in place changes nothing. One that fails after it is finished as far as possible and reported. Nobody
 * is kicked. One reload at a time, started on the main thread; a failure completes the future, it is never thrown.
 */
public final class DataReload {
    /** Recipes that were put back, and recipes that were taken out again. */
    public static final String RECIPES_RESTORED = "recipes-restored";
    public static final String RECIPES_REMOVED_AGAIN = "recipes-removed-again";

    /** How long the end of somebody else's reload is waited for, and how often it is looked at. */
    static final int WAIT_SECONDS = 30;
    private static final Duration LOOK = Duration.ofMillis(100);
    private static final int LOOKS = WAIT_SECONDS * 10;
    private static final int WAIT_TRIES = 10;

    private final DataServer server;
    private final RecipeKeeper recipes;
    private final HelpKeeper help;
    private final PackFiles files;
    private final Tasks tasks;
    private final DataProblem.Texts texts;
    private boolean resent;

    DataReload(DataServer server, RecipeKeeper recipes, HelpKeeper help, PackFiles files, Tasks tasks, DataProblem.Texts texts) {
        this.server = Objects.requireNonNull(server, "server");
        this.recipes = Objects.requireNonNull(recipes, "recipes");
        this.help = Objects.requireNonNull(help, "help");
        this.files = Objects.requireNonNull(files, "files");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.texts = Objects.requireNonNull(texts, "texts");
    }

    /**
     * @param unloaded true for a recipe holder of a plugin that the running operation unloaded
     * @param warn     takes a line about an old pack file that could not be closed, seconds after the reload
     */
    public static DataReload live(Internals internals, LifecycleHandlers handlers, HelpKeeper help, Predicate<Object> unloaded, Tasks tasks,
                                  DataProblem.Texts texts, Consumer<String> warn) {
        var files = new PackFiles(tasks, new LivePackRoots(internals.packs()), PackFiles::opened,
            (jar, thrown) -> warn.accept(texts.apply(DataProblem.OLD_PACK, List.of(String.valueOf(jar.getFileName()), DataProblem.cause(thrown)))));
        return new DataReload(new LiveDataServer(internals.commands(), internals.packs(), handlers, texts), new RecipeKeeper(RecipeTable.live(), unloaded), help, files, tasks, texts);
    }

    /** One reload from start to end. */
    private final class Run {
        final StepRecorder rec;
        final CompletableFuture<List<CleanCount>> out = new CompletableFuture<>();
        final List<String> residues = new ArrayList<>();
        RecipeKeeper.Restored restored = RecipeKeeper.Restored.NOTHING;
        Object commandsBefore;
        Object registrarBefore;
        Collection<String> selectedBefore;
        RecipeKeeper.Snapshot recipesBefore;
        Object helpBefore;
        Throwable failure;

        Run(StepRecorder rec) {
            this.rec = rec;
        }

        void recipeFailed(String recipe, Throwable thrown) {
            residues.add(texts.apply(DataProblem.RECIPE, List.of(recipe, DataProblem.cause(thrown))));
        }
    }

    /**
     * @param reloadedJars the jars that plugins of this operation ran from before and that no loaded plugin runs from now; the
     *                     file systems of their bundled packs are let go
     * @return the counts, also recipes; fails with an {@link EngineException} of step DATA, left INTACT
     */
    public CompletableFuture<List<CleanCount>> reload(StepRecorder rec, Collection<Path> reloadedJars) {
        resent = false;
        var run = new Run(Objects.requireNonNull(rec, "rec"));
        guarded(run, () -> {
            files.remember(reloadedJars);
            whenIdle(run, LOOKS, () -> start(run));
        });
        return run.out;
    }

    /** A plugin that ran from this jar is being taken down; its pack is let go after the next data reload. Never throws. */
    public void takenDown(Path jar) {
        files.remember(List.of(jar));
    }

    /** The server has finished a data reload, whoever caused it. */
    public void serverReloaded() {
        files.reloadFinished();
    }

    /** True when the last reload went through, so every player has been sent the commands by the server. */
    public boolean resentByServer() {
        return resent;
    }

    /** Runs {@code then} when no other reload is under way, at the latest after the wait: an earlier one may have failed for good. */
    private void whenIdle(Run run, int looks, Runnable then) {
        if (looks == 0 || server.registrarUsesLiveCommands()) {
            then.run();
        } else {
            tasks.asyncLater(LOOK, () -> guarded(run, () -> tasks.main(() -> guarded(run, () -> whenIdle(run, looks - 1, then)))));
        }
    }

    private void start(Run run) {
        CompletableFuture<Void> reload;
        try (var scope = run.rec.enter(Step.DATA, PluginId.OPERATION)) {
            run.commandsBefore = server.commands();
            run.registrarBefore = server.registrar();
            run.selectedBefore = server.selected();
            run.recipesBefore = recipes.snapshot();
            run.helpBefore = help.snapshot();
            reload = call();
            await(run, reload);
        }
        // Nothing is undone before the server's reload has ended, whatever came out of the wait.
        if (reload.isDone()) reloaded(run, reload);
        else reload.whenComplete((done, thrown) -> guarded(run, () -> tasks.main(() -> guarded(run, () -> reloaded(run, reload)))));
    }

    /** Pack discovery runs plugin code outside the future, so it can throw. */
    private CompletableFuture<Void> call() {
        try {
            return server.reload(server.discover());
        } catch (Throwable e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The wait goes on after an error of other code, so the server does not tick in the middle of the reload. */
    private void await(Run run, CompletableFuture<Void> reload) {
        for (var tries = 0; tries < WAIT_TRIES && !reload.isDone(); tries++) {
            try {
                server.await(reload);
            } catch (Throwable e) {
                run.residues.add(texts.apply(DataProblem.WAIT_BROKEN, List.of(DataProblem.cause(e))));
                if (e instanceof VirtualMachineError) return;
            }
        }
    }

    private void reloaded(Run run, CompletableFuture<Void> reload) {
        boolean kept;
        try (var scope = run.rec.enter(Step.DATA, PluginId.OPERATION)) {
            run.failure = reload.handle((done, thrown) -> thrown).join();
            kept = server.commands() == run.commandsBefore;
            if (kept) undo(run);
            else applied(run);
        }
        // The future is completed outside the scope: what depends on it may measure its own steps.
        if (kept) fail(run, run.failure == null ? texts.apply(DataProblem.KEPT_OLD, List.of()) : DataProblem.cause(run.failure));
        else if (server.registrarUsesLiveCommands()) finish(run);
        else afterOther(run);
    }

    /** The new data is in use. */
    private void applied(Run run) {
        if (run.failure != null) {
            // A reload of somebody else that went through inside ours leaves the registrar on our dead tree.
            if (!server.registrarUsesLiveCommands()) server.repair(server.registrar());
            server.validity(run.registrarBefore);
            run.residues.addAll(server.finishFailedTail());
        }
        putBack(run);
    }

    private void afterOther(Run run) {
        whenIdle(run, LOOKS, () -> {
            // Somebody else's reload ended meanwhile and made the recipes and help topics new once more.
            if (!server.registrarUsesLiveCommands()) {
                run.residues.add(texts.apply(DataProblem.OTHER_RELOAD, List.of(String.valueOf(WAIT_SECONDS))));
                server.repair(server.registrar());
            }
            putBack(run);
            finish(run);
        });
    }

    /** The server kept its old data; only the registrar and the pack selection may have moved. */
    private void undo(Run run) {
        if (!server.registrarUsesLiveCommands()) server.repair(run.registrarBefore);
        else server.validity(run.registrarBefore);
        server.select(run.selectedBefore);
    }

    private void putBack(Run run) {
        try {
            var now = recipes.restore(run.recipesBefore, (key, thrown) -> run.recipeFailed(String.valueOf(key), thrown));
            run.restored = run.restored.plus(now);
        } catch (Throwable e) {
            run.recipeFailed("*", e);
        }
        try {
            help.restore(run.helpBefore);
        } catch (Throwable e) {
            run.residues.add(texts.apply(DataProblem.HELP, List.of(DataProblem.cause(e))));
        }
    }

    private void finish(Run run) {
        if (!run.restored.old().isEmpty()) {
            run.residues.add(texts.apply(DataProblem.RECIPE_TAGS, List.of(String.join(", ", run.restored.old()))));
        }
        if (run.failure != null) {
            fail(run, texts.apply(DataProblem.LATE_FAILURE, List.of(DataProblem.cause(run.failure))));
            return;
        }
        resent = true;
        files.reloadFinished();
        if (!run.residues.isEmpty()) {
            fail(run, String.join("; ", run.residues));
            return;
        }
        var counts = new ArrayList<CleanCount>();
        if (run.restored.added() > 0) counts.add(new CleanCount(RECIPES_RESTORED, run.restored.added()));
        if (run.restored.removed() > 0) counts.add(new CleanCount(RECIPES_REMOVED_AGAIN, run.restored.removed()));
        run.out.complete(List.copyOf(counts));
    }

    private void guarded(Run run, Runnable part) {
        try {
            part.run();
        } catch (Throwable e) {
            run.failure = e;
            try {
                fail(run, DataProblem.cause(e));
            } catch (Throwable second) {
                // No memory or stack even for the report: the waiting operation must end all the same.
                run.out.completeExceptionally(e);
            }
        }
    }

    private void fail(Run run, String message) {
        run.out.completeExceptionally(new EngineException(Step.DATA, PluginId.OPERATION, Left.INTACT, Optional.empty(), run.residues, message, plain(run.failure)));
    }

    /** Same stack, but no object of a plugin class, so that a kept failure cannot hold a class loader. */
    private static Throwable plain(Throwable thrown) {
        if (thrown == null) return null;
        var copy = new RuntimeException(DataProblem.cause(thrown));
        copy.setStackTrace(thrown.getStackTrace());
        return copy;
    }
}
