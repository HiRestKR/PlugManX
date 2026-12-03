package kr.hirest.plugman.paper.data;

import kr.hirest.plugman.core.platform.EngineException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Errors of other code that come out of the wait while the reload of the server goes on. */
@Timeout(120)
class DataReloadWaitTest {
    private final FakeServer server = new FakeServer();
    private final FakeRecipes recipes = new FakeRecipes();
    private final ManualTasks tasks = new ManualTasks();
    private final List<String> help = new ArrayList<>();
    private final OpenScopes rec = new OpenScopes();
    private final CompletableFuture<Void> running = new CompletableFuture<>();
    private final Object old = server.commands;
    private Object newTree;
    private final DataReload reload = new DataReload(server, new RecipeKeeper(recipes, holder -> false), new HelpKeeper() {
        @Override
        public Object snapshot() {
            return "topics";
        }

        @Override
        public void restore(Object snapshot) {
            help.add("restore");
        }
    }, new PackFiles(tasks, () -> Optional.of(Set.of()), jar -> Optional.empty(), (jar, thrown) -> {
    }), tasks, DataProblem::english);

    /** The reload has made the new command tree and works on. */
    @BeforeEach
    void startedReload() {
        recipes.load("bread");
        recipes.code("other:one", "other");
        server.reload = s -> {
            newTree = new Object();
            s.registrarTree = newTree;
            s.context = "new context";
            return running;
        };
    }

    private void end() {
        server.commands = newTree;
        recipes.load("bread");
        running.complete(null);
    }

    private static Runnable throwing(Throwable thrown) {
        return () -> {
            if (thrown instanceof Error error) throw error;
            throw (RuntimeException) thrown;
        };
    }

    private EngineException failure(CompletableFuture<?> future) {
        return assertInstanceOf(EngineException.class, assertThrows(ExecutionException.class, future::get).getCause());
    }

    @Test
    void theWaitGoesOnAfterAnErrorOfOtherCodeAndTheReloadIsFinishedNormally() {
        server.waits.addAll(List.of(throwing(new IllegalStateException("packet")), throwing(new AssertionError("chunk")), this::end));
        var thrown = failure(reload.reload(rec, List.of()));
        assertEquals(List.of(DataProblem.WAIT_BROKEN.english(List.of("java.lang.IllegalStateException: packet")),
            DataProblem.WAIT_BROKEN.english(List.of("java.lang.AssertionError: chunk"))), thrown.residues());
        assertEquals(3, server.awaited);
        assertSame(newTree, server.registrarTree);
        assertFalse(server.log.contains("repair"));
        assertTrue(recipes.table.containsKey("other:one"));
        assertEquals(List.of("restore"), help);
        assertTrue(reload.resentByServer());
        assertEquals(0, rec.open);
    }

    @Test
    void nothingIsUndoneWhileTheReloadRunsAndItsEndIsFinishedOnMain() {
        server.waits.add(throwing(new IllegalStateException("again and again")));
        var future = reload.reload(rec, List.of());
        assertEquals(10, server.awaited);
        assertFalse(future.isDone());
        assertSame(newTree, server.registrarTree, "the registrar still serves the reload");
        assertEquals(List.of("vanilla", "Plugin/new"), server.selected);
        assertEquals(List.of(), help);
        tasks.round();
        assertFalse(future.isDone());
        end();
        assertFalse(future.isDone(), "not on the thread that completes it");
        tasks.round();
        assertEquals(10, failure(future).residues().size());
        assertTrue(recipes.table.containsKey("other:one"));
        assertEquals(List.of("restore"), help);
        assertFalse(server.log.contains("repair"));
        assertEquals(0, rec.open);
    }

    @Test
    void afterAVirtualMachineErrorTheWaitIsNotRepeated() {
        server.waits.add(throwing(new OutOfMemoryError("heap")));
        var future = reload.reload(rec, List.of());
        assertEquals(1, server.awaited);
        assertFalse(future.isDone());
        assertSame(newTree, server.registrarTree);
        end();
        tasks.round();
        assertTrue(failure(future).getMessage().contains("heap"));
        assertTrue(recipes.table.containsKey("other:one"));
    }

    @Test
    void aReloadThatFailsAfterTheBrokenWaitIsUndoneThen() {
        server.waits.add(throwing(new OutOfMemoryError("heap")));
        var future = reload.reload(rec, List.of());
        running.completeExceptionally(new IllegalStateException("bad data"));
        tasks.round();
        assertEquals("java.lang.IllegalStateException: bad data", failure(future).getMessage());
        assertSame(old, server.registrarTree);
        assertEquals("old context", server.context);
        assertEquals(List.of("vanilla"), server.selected);
        assertEquals(1, failure(future).residues().size(), "what broke the wait is named too");
    }

    @Test
    void anErrorThatEscapesTheCallItselfIsAFailureAndUndone() {
        server.reload = s -> {
            throw new AssertionError("call");
        };
        assertEquals("java.lang.AssertionError: call", failure(reload.reload(rec, List.of())).getMessage());
        assertEquals(List.of("vanilla"), server.selected);
        assertTrue(server.invalid);
    }

    @Test
    void anErrorWhileFinishingTheHoppedEndCompletesTheFuture() {
        server.waits.add(throwing(new OutOfMemoryError("heap")));
        var future = reload.reload(rec, List.of());
        running.completeExceptionally(new IllegalStateException("bad data"));
        server.repairThrows = new StackOverflowError("repair");
        tasks.round();
        assertEquals("java.lang.StackOverflowError: repair", failure(future).getMessage());
        assertEquals(0, rec.open);
    }

    @Test
    void oldTagsAreOneResidue() {
        server.waits.add(this::end);
        recipes.code("other:two", "two");
        recipes.old.addAll(Set.of("other:one", "other:two"));
        assertEquals(List.of(DataProblem.RECIPE_TAGS.english(List.of("other:one, other:two"))), failure(reload.reload(rec, List.of())).residues());
        assertTrue(recipes.table.containsKey("other:two"));
    }
}
