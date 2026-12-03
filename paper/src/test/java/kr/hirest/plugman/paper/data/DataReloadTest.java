package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(120)
class DataReloadTest {
    private static final Path JAR = Path.of("old.jar");

    private final FakeServer server = new FakeServer();
    private final FakeRecipes recipes = new FakeRecipes();
    private final ManualTasks tasks = new ManualTasks();
    private final List<String> help = new ArrayList<>();
    private RuntimeException helpThrows;
    private final FileSystem system = FileSystems.getDefault();
    private final PackFiles files = new PackFiles(tasks, () -> Optional.of(Set.of(system)), jar -> Optional.of(new PackFiles.Opened(system, jar)), (jar, thrown) -> {
    });
    private final DataReload reload = new DataReload(server, new RecipeKeeper(recipes, holder -> false), new HelpKeeper() {
        @Override
        public Object snapshot() {
            help.add("snapshot");
            return "topics";
        }

        @Override
        public void restore(Object snapshot) {
            help.add("restore " + snapshot);
            if (helpThrows != null) throw helpThrows;
        }
    }, files, tasks, DataProblem::english);

    private final OpenScopes rec = new OpenScopes();

    /** Another plugin added a recipe and removed bread; the data has bread. */
    @BeforeEach
    void recipes() {
        recipes.load("bread", "torch");
        recipes.remove("bread");
        recipes.code("other:one", "other");
        recipes.log.clear();
    }

    private CompletableFuture<Void> loaded(CompletableFuture<Void> future) {
        recipes.load("bread", "torch");
        return future;
    }

    private EngineException failure(CompletableFuture<?> future) {
        var thrown = assertInstanceOf(EngineException.class, assertThrows(ExecutionException.class, future::get).getCause());
        assertEquals(Step.DATA, thrown.step());
        assertEquals(PluginId.OPERATION, thrown.id());
        assertEquals(Left.INTACT, thrown.left());
        assertFalse(reload.resentByServer() && thrown.residues().isEmpty());
        assertEquals(0, rec.open);
        return thrown;
    }

    private void keptRecipes() {
        assertTrue(recipes.table.containsKey("other:one"));
        assertFalse(recipes.table.containsKey("bread"));
        assertTrue(recipes.table.containsKey("torch"));
    }

    @Test
    void aSuccessfulReloadKeepsTheRecipesAndHelpOfOthersAndCountsThem() throws Exception {
        server.reload = s -> loaded(s.succeed());
        var counts = reload.reload(rec, List.of(JAR)).get();
        assertEquals(List.of(new CleanCount("recipes-restored", 1), new CleanCount("recipes-removed-again", 1)), counts);
        keptRecipes();
        assertEquals(1, recipes.finished);
        assertEquals(List.of("snapshot", "restore topics"), help);
        assertEquals(List.of("discover", "reload [vanilla, Plugin/new]"), server.log);
        assertTrue(reload.resentByServer());
        assertEquals(1, tasks.later.size(), "the old pack file is looked at later");
        assertEquals(0, rec.open);
    }

    @Test
    void aFailureBeforeTheNewDataRepairsTheRegistrarAndTouchesNothingElse() {
        var old = server.commands;
        server.reload = s -> s.failEarly(new IllegalStateException("bad tag file"));
        var thrown = failure(reload.reload(rec, List.of(JAR)));
        assertEquals("java.lang.IllegalStateException: bad tag file", thrown.getMessage());
        assertSame(old, server.registrarTree);
        assertEquals("old context", server.context);
        assertTrue(server.invalid);
        assertEquals(List.of("vanilla"), server.selected);
        assertEquals(List.of("snapshot"), help);
        assertEquals(List.of(), recipes.log);
        assertEquals(0, recipes.finished);
        assertFalse(reload.resentByServer());
        assertTrue(tasks.later.isEmpty());
        assertEquals(1, files.waiting(), "waits for a reload that goes through");
    }

    @Test
    void theValidityIsRestoredAsItWasAlsoWhenItWasValid() {
        server.invalid = false;
        server.reload = s -> s.failEarly(new IllegalStateException("x"));
        failure(reload.reload(rec, List.of()));
        assertFalse(server.invalid);
    }

    @Test
    void aThrowingPackDiscoveryIsAFailureOfTheFuture() {
        server.discoverThrows = new IllegalStateException("plugin pack handler");
        var thrown = failure(reload.reload(rec, List.of()));
        assertTrue(thrown.getMessage().contains("plugin pack handler"));
        assertEquals(List.of("discover"), server.log, "nothing to repair");
        assertTrue(server.invalid);
    }

    @Test
    void aFutureWithoutErrorThatChangedNothingIsAFailure() {
        server.reload = s -> CompletableFuture.completedFuture(null);
        assertEquals(DataProblem.KEPT_OLD.english(List.of()), failure(reload.reload(rec, List.of())).getMessage());
    }

    @Test
    void aLateFailureIsFinishedRestoredAndReported() {
        server.reload = s -> loaded(s.failLate(new RuntimeException("wrapped", new IllegalStateException("command handler"))));
        server.tail = List.of("the commands of X could not be registered again: no");
        var thrown = failure(reload.reload(rec, List.of(JAR)));
        assertEquals("the new data is in use, but a later step of the reload failed: java.lang.IllegalStateException: command handler", thrown.getMessage());
        assertEquals(server.tail, thrown.residues());
        assertTrue(server.log.contains("tail on live"));
        assertTrue(server.invalid, "the server did not close the registrar");
        keptRecipes();
        assertEquals(List.of("snapshot", "restore topics"), help);
        assertFalse(reload.resentByServer(), "the engine sends the commands");
        assertEquals(1, files.waiting());
    }

    @Test
    void anotherReloadInsideOursWhileOursFailsLeavesTheRegistrarOnTheLiveTree() {
        server.reload = s -> {
            loaded(s.succeed());
            return s.failEarly(new IllegalStateException("ours"));
        };
        failure(reload.reload(rec, List.of()));
        assertTrue(server.registrarUsesLiveCommands());
        assertEquals("new context", server.context, "not the context of before both");
        assertTrue(server.log.contains("tail on live"), server.log.toString());
        assertTrue(server.invalid);
        keptRecipes();
    }

    @Test
    void waitsForAReloadThatIsUnderWayAndRunsThen() throws Exception {
        server.registrarTree = new Object();
        server.reload = s -> loaded(s.succeed());
        var future = reload.reload(rec, List.of());
        tasks.round();
        tasks.round();
        assertFalse(future.isDone());
        assertEquals(List.of(), server.log);
        server.succeed();
        recipes.code("late:one", "added by the other reload");
        tasks.round();
        assertEquals(List.of("discover", "reload [vanilla, Plugin/new]"), server.log);
        assertEquals(new CleanCount("recipes-restored", 2), future.get().getFirst(), "the state is taken after the wait");
    }

    @Test
    void anEarlierFailedReloadIsNotWaitedForForEverAndOursRepairsIt() throws Exception {
        server.registrarTree = new Object();
        server.reload = s -> loaded(s.succeed());
        var future = reload.reload(rec, List.of());
        for (var i = 0; i < DataReload.WAIT_SECONDS * 10; i++) {
            assertFalse(future.isDone());
            tasks.round();
        }
        assertEquals(2, future.get().size());
        assertTrue(server.registrarUsesLiveCommands());
        assertTrue(reload.resentByServer());
    }

    @Test
    void aReloadThatStartedInsideOursAndEndsLaterIsRestoredToo() throws Exception {
        server.reload = s -> {
            loaded(s.succeed());
            s.registrarTree = new Object();
            return CompletableFuture.completedFuture(null);
        };
        var future = reload.reload(rec, List.of());
        keptRecipes();
        assertFalse(future.isDone());
        loaded(server.succeed());
        tasks.round();
        keptRecipes();
        assertEquals(2, recipes.finished, "once per recipe manager");
        assertEquals(List.of(new CleanCount("recipes-restored", 2), new CleanCount("recipes-removed-again", 2)), future.get());
        assertEquals(List.of("snapshot", "restore topics", "restore topics"), help);
    }

    @Test
    void aReloadInsideOursThatNeverEndsIsReportedAndTheRegistrarRepaired() {
        server.reload = s -> {
            loaded(s.succeed());
            s.registrarTree = new Object();
            return CompletableFuture.completedFuture(null);
        };
        var future = reload.reload(rec, List.of(JAR));
        for (var i = 0; i < DataReload.WAIT_SECONDS * 10; i++) tasks.round();
        var thrown = failure(future);
        assertEquals(List.of(DataProblem.OTHER_RELOAD.english(List.of("30"))), thrown.residues());
        assertTrue(server.registrarUsesLiveCommands());
        assertTrue(reload.resentByServer(), "our reload did send the commands");
    }

    @Test
    void aFutureThatIsNotDoneYetIsFinishedOnMain() {
        var later = new CompletableFuture<Void>();
        server.reload = s -> {
            loaded(s.succeed());
            return later;
        };
        var future = reload.reload(rec, List.of());
        later.complete(null);
        assertFalse(future.isDone());
        tasks.round();
        assertTrue(future.isDone() && !future.isCompletedExceptionally());
        keptRecipes();
    }

    @Test
    void recipesAndHelpThatCannotBePutBackAreNamedAfterEverythingElseWasDone() {
        recipes.code("other:two", "two");
        recipes.failing.add("other:one");
        helpThrows = new IllegalStateException("index");
        server.reload = s -> loaded(s.succeed());
        var thrown = failure(reload.reload(rec, List.of(JAR)));
        assertEquals(List.of("the recipe other:one could not be put back: java.lang.IllegalStateException: refused other:one",
            "the help topics could not be put back: java.lang.IllegalStateException: index"), thrown.residues());
        assertTrue(recipes.table.containsKey("other:two"));
        assertTrue(reload.resentByServer());
        assertEquals(1, tasks.later.size(), "the old pack left with this reload");
    }

    @Test
    void anErrorInAStepThatWasPutOffCompletesTheFutureToo() {
        for (var error : List.of(new AssertionError("assert"), new StackOverflowError("deep"), new OutOfMemoryError("test"))) {
            server.registrarTree = new Object();
            server.snapshotThrows = error;
            var future = reload.reload(rec, List.of());
            server.registrarTree = server.commands;
            tasks.round();
            assertTrue(future.isDone(), error.toString());
            assertTrue(failure(future).getMessage().contains(error.getMessage()));
        }
    }

    @Test
    void theJarOfATakenDownPluginIsLetGoAfterAReloadOfAnyCause() {
        reload.takenDown(JAR);
        assertEquals(1, files.waiting());
        assertTrue(tasks.later.isEmpty());
        reload.serverReloaded();
        assertEquals(1, tasks.later.size());
    }

    @Test
    void whenTheTasksCloseDuringTheWaitTheFutureFails() {
        server.registrarTree = new Object();
        var future = reload.reload(rec, List.of());
        tasks.closed = true;
        tasks.round();
        assertTrue(failure(future).getMessage().contains("closed"));
    }

    @Test
    void theFailureKeepsNoThrowableOfAPlugin() {
        var original = new IllegalStateException("from a plugin");
        server.reload = s -> s.failEarly(original);
        var cause = failure(reload.reload(rec, List.of())).getCause();
        assertNotSame(original, cause);
        assertSame(RuntimeException.class, cause.getClass());
    }

    @Test
    void everyProblemHasItsOwnIdAndATextWithoutOpenPlaces() {
        var ids = new java.util.HashSet<String>();
        for (var problem : DataProblem.values()) {
            assertTrue(ids.add(problem.id()), problem.id());
            assertFalse(problem.english(List.of("a", "b")).contains("%s"), problem.name());
        }
    }
}
