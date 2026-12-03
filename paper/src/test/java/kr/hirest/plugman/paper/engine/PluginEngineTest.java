package kr.hirest.plugman.paper.engine;

import io.papermc.paper.registry.event.RegistryEvents;
import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.paper.clean.CleanStep;
import kr.hirest.plugman.paper.clean.CleanRun;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginEngineTest {
    private static final List<String> DOWN = List.of("find", "begin operation", "begin UNLOAD", "[CLEAN", "ui", "]CLEAN", "[DISABLE",
        "other disable listeners", "[DISABLE code", "onDisable", "]DISABLE code", "]DISABLE", "[CLEAN", "permissions", "plugin-list", "providers", "commands", "loaders",
        "]CLEAN", "[VERIFY_CLEAN", "verify", "]VERIFY_CLEAN");

    @TempDir
    Path folder;

    private final EngineRig rig = new EngineRig();

    @AfterEach
    void closeJars() throws Exception {
        rig.closeJars();
    }

    // ---- threads ----

    @Test
    void everythingButPrepareIsRefusedOutsideOfAMainTask() throws Exception {
        rig.plugin(true);
        var engine = rig.engine();
        var jar = rig.prepared(folder);
        rig.main = false;
        assertThrows(IllegalStateException.class, () -> engine.unload(EngineRig.ID, rig));
        assertThrows(IllegalStateException.class, () -> engine.disable(EngineRig.ID, rig));
        assertThrows(IllegalStateException.class, () -> engine.load(jar, LoadRig.options(false), rig));
        assertThrows(IllegalStateException.class, () -> engine.quiet(EngineRig.ID));
        assertThrows(IllegalStateException.class, () -> engine.finishOperation(rig));
        assertThrows(IllegalStateException.class, () -> engine.dataReload(rig));
        assertEquals(List.of(), rig.log);
        rig.main = true;
        engine.discard(jar);
        var failed = assertThrows(ExecutionException.class, () -> engine.prepare(folder.resolve("x.jar"), LoadRig.options(false)).get());
        var problem = assertInstanceOf(EngineException.class, failed.getCause(), "prepare on main");
        assertEquals(Step.PREPARE, problem.step());
        assertEquals(Left.INTACT, problem.left());
    }

    // ---- unload ----

    @Test
    void unloadRunsTheStepsInOrderAndTimesOnlyOnDisableAsPluginCode() throws Exception {
        rig.plugin(true);
        var ticket = rig.engine().unload(EngineRig.ID, rig);
        assertEquals(DOWN, rig.log);
        assertTrue(rig.balanced());
        assertEquals(EngineRig.LOADER, ticket.loaders().getFirst().get());
        assertEquals(List.of("permissions", "plugin-list", "loaders"), ticket.cleaned().stream().map(CleanCount::what).toList());
        assertEquals(List.of(), ticket.residues());
        assertEquals("1", ticket.version());
        assertEquals(Path.of("running.jar"), ticket.jar());
        assertEquals(List.of(), rig.counted, "a ticket carries its own counts");
    }

    @Test
    void anUnknownPluginIsIntactAndNothingBegins() {
        var failed = assertThrows(EngineException.class, () -> rig.engine().unload(EngineRig.ID, rig));
        assertEquals(Step.PLAN, failed.step());
        assertEquals(Left.INTACT, failed.left());
        assertEquals(List.of("find"), rig.log);
        assertFalse(rig.state.active());
    }

    @Test
    void whatFailsBeforeTheFirstStepLeavesThePluginIntact() {
        for (var line : List.of("find", "begin operation", "begin UNLOAD")) {
            var r = new EngineRig();
            r.plugin(true);
            r.failAt = line;
            var failed = assertThrows(EngineException.class, () -> r.engine().unload(EngineRig.ID, r), line);
            assertEquals(Left.INTACT, failed.left(), line);
            assertTrue(failed.ticket().isEmpty());
            assertEquals(1, r.plugins.size());
            assertFalse(r.log.contains("ui"));
            assertPlain(failed);
        }
    }

    /** Every step and the server's disable, with an exception and an Error: the rest still runs. */
    @Test
    void aFailureAtAnyLaterLineIsAResidueAndTheRestStillRuns() throws Exception {
        for (var thrown : List.of(new IllegalStateException("boom"), new NoClassDefFoundError("boom"))) {
            for (var line : List.of("ui", "other disable listeners", "onDisable", "permissions", "loaders", "verify")) {
                var r = new EngineRig();
                r.plugin(true);
                r.failAt = line;
                r.failure = thrown;
                var ticket = r.engine().unload(EngineRig.ID, r);
                assertTrue(ticket.residues().stream().anyMatch(text -> text.contains("boom")), line + " " + ticket.residues());
                assertTrue(r.log.containsAll(List.of("ui", "other disable listeners", "permissions", "plugin-list", "loaders", "verify")), line);
                assertTrue(r.balanced(), line);
                assertEquals(List.of(), r.plugins, line);
            }
        }
    }

    @Test
    void aFailureOfAFatalStepForbidsTheLoadAndSaysWhatIsLeft() {
        rig.plugin(true);
        rig.failAt = "plugin-list";
        var failed = assertThrows(EngineException.class, () -> rig.engine().unload(EngineRig.ID, rig));
        assertEquals(Step.CLEAN, failed.step());
        assertEquals(Left.DISABLED_LISTED, failed.left());
        assertEquals(EngineRig.LOADER, failed.ticket().orElseThrow().loaders().getFirst().get(), "the loaders were closed all the same");
        assertTrue(failed.getMessage().contains("plugin-list") && failed.getMessage().contains("boom"));
        assertTrue(rig.log.contains("loaders"));
        assertPlain(failed);
    }

    @Test
    void aFatalFailureAfterTheEntryIsGoneIsRemoved() {
        var plugin = rig.plugin(true);
        rig.failAt = "plugin-list";
        rig.failure = new IllegalStateException("late");
        rig.plugins.clear();
        rig.plugins.add(plugin);
        var engine = rig.engine();
        var target = rig.plugins;
        rig.failure = new IllegalStateException("late") {
            @Override
            public String getMessage() {
                target.clear();
                return "late";
            }
        };
        assertEquals(Left.REMOVED, assertThrows(EngineException.class, () -> engine.unload(EngineRig.ID, rig)).left());
    }

    @Test
    void whatIsStillRegisteredAfterAllStepsIsAResidue() throws Exception {
        rig.plugin(true);
        rig.left.add(Reason.of(MessageKey.RESIDUE_CLASS_LOADER_LIST, "Target"));
        assertEquals(List.of("residue.class-loader-list[Target]"), rig.engine().unload(EngineRig.ID, rig).residues());
    }

    @Test
    void anEntryThatStaysAlthoughNoStepFailedIsFoundByTheLastLook() {
        rig.plugin(true);
        rig.entryStays = true;
        var failed = assertThrows(EngineException.class, () -> rig.engine().unload(EngineRig.ID, rig));
        assertEquals(Step.VERIFY_CLEAN, failed.step());
        assertEquals(Left.DISABLED_LISTED, failed.left());
        assertEquals("failure.still-listed[Target]", failed.getMessage());
        assertTrue(failed.ticket().isPresent());
    }

    @Test
    void aDeadEntryIsDroppedWithAnEmptyTicket() throws Exception {
        rig.plugin(false);
        var ticket = rig.engine().unload(EngineRig.ID, rig);
        assertEquals(List.of(), ticket.loaders());
        assertEquals(List.of(), ticket.cleaned());
        assertEquals(List.of(), rig.plugins);
        assertFalse(rig.log.contains("[DISABLE"));
        assertTrue(rig.log.containsAll(List.of("ui", "permissions", "plugin-list", "loaders")), "cleaned as thoroughly as a running one");
    }

    @Test
    void aPluginThatTheServerLeavesEnabledIsDisabledDirectly() throws Exception {
        rig.plugin(true);
        rig.serverLeavesEnabled = true;
        var ticket = rig.engine().unload(EngineRig.ID, rig);
        var at = rig.log.indexOf("direct onDisable");
        assertEquals("[DISABLE code", rig.log.get(at - 1), "plugin code");
        assertTrue(ticket.residues().getFirst().contains("did not disable"), ticket.residues().toString());
    }

    // ---- disable ----

    @Test
    void disableCleansAndKeepsTheEntry() throws Exception {
        rig.plugin(true);
        var ticket = rig.engine().disable(EngineRig.ID, rig);
        assertEquals(1, rig.plugins.size());
        assertEquals(List.of(CleanSteps.Mode.DISABLE), rig.modes);
        assertEquals(1, ticket.loaders().size());
        var again = assertThrows(EngineException.class, () -> rig.engine().disable(EngineRig.ID, rig));
        assertEquals(Left.INTACT, again.left());
        assertEquals(Step.PLAN, again.step());
        assertEquals(List.of(), rig.engine().unload(EngineRig.ID, rig).loaders(), "then the entry can be dropped");
    }

    @Test
    void aFailedDisableIsListedAsDisabled() {
        rig.plugin(true);
        rig.failAt = "plugin-list";
        assertEquals(Left.DISABLED_LISTED, assertThrows(EngineException.class, () -> rig.engine().disable(EngineRig.ID, rig)).left());
    }

    // ---- quiet ----

    @Test
    void quietAsksEveryInstanceOfTheNameUntilEachIsQuiet() throws Exception {
        var engine = rig.engine();
        assertTrue(engine.quiet(EngineRig.ID), "nothing was taken down");
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        rig.quietAnswers.addAll(List.of(true, false));
        assertFalse(engine.quiet(EngineRig.ID));
        rig.log.clear();
        rig.quietAnswers.add(true);
        assertTrue(engine.quiet(EngineRig.ID));
        assertEquals(List.of("asked quiet"), rig.log, "the quiet one is not asked again");
        engine.finishOperation(rig);
        rig.quietAnswers.add(false);
        assertTrue(engine.quiet(EngineRig.ID), "forgotten at finish");
    }

    // ---- load ----

    @Test
    void aLoadUsesItsJarUpAndIsTimedAndTellsTheListener() throws Exception {
        var engine = rig.engine();
        var jar = rig.prepared(folder);
        assertEquals(Instant.EPOCH, engine.times().loadedAt(EngineRig.ID));
        var loaded = engine.load(jar, LoadRig.options(false), rig.load);
        assertEquals(EngineRig.ID, loaded.id());
        assertEquals("displaced-labels", loaded.displaced().getFirst().what());
        assertEquals(List.of("begin operation", "listener [tp.Main]"), rig.log, "the operation begins before the first change");
        assertEquals(Instant.EPOCH.plusSeconds(50), engine.times().loadedAt(EngineRig.ID));
        assertThrows(IllegalStateException.class, () -> engine.load(jar, LoadRig.options(false), rig.load));
        assertThrows(IllegalStateException.class, () -> engine.discard(jar));
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        assertEquals(Instant.EPOCH, engine.times().loadedAt(EngineRig.ID));
    }

    @Test
    void aListenerThatFailsIsReportedAndTheLoadStands() throws Exception {
        rig.failAt = "listener [tp.Main]";
        assertEquals(EngineRig.ID, rig.engine().load(rig.prepared(folder), LoadRig.options(false), rig.load).id());
        assertTrue(rig.problems.getFirst().contains("boom"));
    }

    @Test
    void aLoadThatFailsAnywhereIsUndoneAndLeavesNothing() throws Exception {
        for (var line : List.of("baseline", "register", "addToTree", "constructor", "list", "onLoad", "enable", "onEnable", "commands plugin true true",
            "commands apply", "blockFlag")) {
            var r = new EngineRig();
            r.load.failAt = line;
            var jar = r.prepared(folder);
            var recorder = new Both(r);
            var failed = assertThrows(EngineException.class, () -> r.engine().load(jar, LoadRig.options(false), recorder), line);
            assertEquals(Left.REMOVED, failed.left(), line);
            assertEquals(List.of(CleanSteps.Mode.FAILED_LOAD), r.modes, line);
            assertEquals(List.of("permissions", "plugin-list", "loaders"), r.counted.stream().map(CleanCount::what).toList(), line);
            assertEquals(1, failed.ticket().orElseThrow().loaders().size());
            assertEquals(List.of(), failed.ticket().get().cleaned(), "no count appears twice");
            assertTrue(failed.getMessage().contains("boom"));
            assertPlain(failed);
            assertTrue(r.balanced(), line);
            assertClosed(r);
            assertEquals(1, r.state.taken().size(), "finish still undoes the rest");
        }
    }

    @Test
    void aLoadThatWasRefusedBeforeItBeganCleansNothing() throws Exception {
        rig.load.listed.put("Target", rig.plugin(true));
        var jar = rig.prepared(folder);
        var failed = assertThrows(EngineException.class, () -> rig.engine().load(jar, LoadRig.options(false), rig.load));
        assertEquals(Left.REMOVED, failed.left());
        assertTrue(failed.ticket().isEmpty());
        assertEquals(List.of(), rig.modes, "the steps by name would hit the plugin that has the name");
        assertEquals(1, rig.plugins.size());
        assertClosed(rig);
    }

    @Test
    void whatARefusingCheckLeavesBehindIsAResidueOfTheLoad() throws Exception {
        rig.load.failAt = "addToTree";
        rig.load.failure = new LoadRefused("no such key", List.of("left over"));
        var jar = rig.prepared(folder);
        var failed = assertThrows(EngineException.class, () -> rig.engine().load(jar, LoadRig.options(false), new Both(rig)));
        assertEquals("no such key", failed.getMessage());
        assertEquals("left over", failed.residues().getFirst());
    }

    /** K4 as amended: REMOVED unless the entry could not be taken out; core then removes it or calls it stuck. */
    @Test
    void anUndoThatLeavesTheEntryListedSaysSo() throws Exception {
        for (var how : List.of("entry stays", "plugin-list", "providers", "commands", "undo dies", "clean")) {
            var r = new EngineRig();
            r.load.failAt = "onLoad";
            r.entryStays = how.equals("entry stays") || how.equals("undo dies");
            r.failStep = how;
            if (how.equals("undo dies")) r.failAt = "begin FAILED_LOAD";
            if (r.entryStays) r.plugins.add(r.load.instance);
            var jar = r.prepared(folder);
            var failed = assertThrows(EngineException.class, () -> r.engine().load(jar, LoadRig.options(false), new Both(r)), how);
            var listed = !how.equals("clean") && !how.equals("commands");
            assertEquals(listed ? Left.DISABLED_LISTED : Left.REMOVED, failed.left(), how);
            assertEquals(Step.LOAD, failed.step(), "the cause is the load, not the undo");
            assertTrue(failed.getMessage().contains("boom"));
            assertClosed(r);
        }
    }

    @Test
    void aPreparedJarCanBeDiscardedOnAnyThread() throws Exception {
        var jar = rig.prepared(folder);
        rig.main = false;
        rig.engine().discard(jar);
        assertClosed(rig);
        assertThrows(IllegalStateException.class, () -> rig.engine().discard(jar));
    }

    private static void assertClosed(EngineRig rig) {
        for (var jar : rig.jars()) assertThrows(IllegalStateException.class, jar::entries, "the jar file is still open");
    }

    @Test
    void whatWasRegisteredByForceIsAResidueWhenTheLoadFailsLater() throws Exception {
        for (var line : List.of("addToTree", "constructor", "onLoad", "onEnable")) {
            var r = new EngineRig(true);
            r.load.bootstrapTypes.add(RegistryEvents.ENCHANTMENT.compose());
            r.load.gate = Optional.of((context, id, options) -> List.of(
                new FeatureFinding(id, Feature.REGISTRY, Support.WORKS, "values differ"),
                new FeatureFinding(id, Feature.REGISTRY_MODIFY, Support.WORKS, "changes"),
                new FeatureFinding(id, Feature.REGISTRY, Support.FORCE_ONLY, "entries stay until the restart")));
            r.load.failAt = line;
            var jar = r.prepared(folder);
            var failed = assertThrows(EngineException.class, () -> r.engine().load(jar, LoadRig.options(false), new Both(r)), line);
            assertEquals("entries stay until the restart", failed.residues().getFirst(), line);
            assertEquals(1, failed.residues().stream().filter(text -> !text.contains("residue.")).count(), failed.residues().toString());
            assertEquals(List.of(), failed.ticket().orElseThrow().residues().stream().filter(text -> text.contains("restart")).toList(), "named once");
            Files.delete(folder.resolve("target.jar"));
        }
    }

    @Test
    void anUndoThatFailsItselfStillClosesTheJar() throws Exception {
        rig.load.failAt = "onLoad";
        rig.failAt = "begin FAILED_LOAD";
        var jar = rig.prepared(folder);
        var failed = assertThrows(EngineException.class, () -> rig.engine().load(jar, LoadRig.options(false), new Both(rig)));
        assertEquals(Left.REMOVED, failed.left());
        assertTrue(failed.residues().getFirst().contains("STEP_ROLLBACK"), failed.residues().toString());
        assertClosed(rig);
    }

    // ---- finish ----

    @Test
    void finishDoesEachPartOnceInOrderAndReleasesEverything() throws Exception {
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        rig.log.clear();
        var report = engine.finishOperation(rig);
        assertEquals(List.of("[FINISH", "recalculate", "hidden", "sweep", "recipes", "settle", "resend", "end operation", "]FINISH"), rig.log);
        assertEquals(List.of(new CleanCount("hidden-entities", 1)), report.cleaned());
        assertEquals(7, report.resent());
        assertEquals(2, report.resendSkipped());
        assertEquals(List.of(), rig.state.taken());
        assertFalse(rig.state.active());
        rig.log.clear();
        rig.tick();
        assertEquals(List.of("sweep", "release-scheduler"), rig.log, "once more in the next tick, then the scheduler forgets the cancellation");
        rig.tick();
        rig.log.clear();
        assertEquals(0, engine.finishOperation(rig).resent(), "a second finish has nothing to do");
        assertEquals(List.of("[FINISH", "]FINISH"), rig.log);
    }

    @Test
    void anythingThatFailsInFinishIsReportedAndTheRestStillRuns() throws Exception {
        for (var thrown : List.of(new IllegalStateException("boom"), new NoClassDefFoundError("boom"))) {
            for (var line : List.of("recalculate", "hidden", "sweep", "recipes", "settle", "resend", "end operation")) {
                var r = new EngineRig();
                r.plugin(true);
                var engine = r.engine();
                engine.unload(EngineRig.ID, r);
                r.failAt = line;
                r.failure = thrown;
                engine.finishOperation(r);
                assertTrue(r.problems.getFirst().contains("boom"), line + r.problems);
                assertTrue(r.log.containsAll(List.of("recalculate", "hidden", "sweep", "recipes", "settle", "resend", "end operation")), line);
                assertFalse(r.state.active());
                assertEquals(List.of(), r.state.taken());
                assertTrue(r.balanced());
            }
        }
    }

    @Test
    void aFinishThatDiesStillClearsTheState() throws Exception {
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        rig.failAt = "recalculate";
        rig.failure = new OutOfMemoryError("boom");
        assertThrows(OutOfMemoryError.class, () -> engine.finishOperation(rig));
        assertFalse(rig.state.active());
        assertTrue(rig.log.contains("end operation"));
        assertTrue(rig.balanced());
    }

    @Test
    void aDataReloadThatEndsAfterTheFinishSaysNothingAboutTheNextOperation() throws Exception {
        var late = new CompletableFuture<List<CleanCount>>();
        rig.data = Optional.of(reloader(true, () -> late));
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        engine.dataReload(rig);
        engine.finishOperation(rig);
        late.complete(List.of());
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        assertEquals(7, engine.finishOperation(rig).resent());
    }

    @Test
    void theNextOperationBeginsFresh() throws Exception {
        var engine = rig.engine();
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        engine.finishOperation(rig);
        rig.plugin(true);
        engine.unload(EngineRig.ID, rig);
        assertEquals(2, rig.log.stream().filter("begin operation"::equals).count());
        assertEquals(1, rig.state.taken().size());
    }

    @Test
    void childrenThatCouldNotBePrunedAreTriedAgainForAtMostASecond() throws Exception {
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        rig.prunePending = true;
        rig.pruneRounds = 2;
        engine.finishOperation(rig);
        assertTrue(rig.log.indexOf("prune") < rig.log.indexOf("resend"), "before the resend fills the pool again");
        for (var i = 0; i < 3; i++) rig.tick();
        assertEquals(3, rig.log.stream().filter("prune"::equals).count());
        assertEquals(List.of(), rig.queued);
        assertEquals(List.of(), rig.problems);

        var stuck = new EngineRig();
        stuck.plugin(true);
        var other = stuck.engine();
        other.unload(EngineRig.ID, stuck);
        stuck.prunePending = true;
        stuck.pruneRounds = 1000;
        other.finishOperation(stuck);
        for (var i = 0; i < 100; i++) stuck.tick();
        assertEquals(22, stuck.log.stream().filter("prune"::equals).count());
        assertEquals(1, stuck.problems.size());
        assertEquals(List.of(), stuck.queued, "and the target is let go");
    }

    @Test
    void whenPlugManXIsBeingDisabledTheLastSweepHappensAtOnce() throws Exception {
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        rig.tasksClosed = true;
        rig.log.clear();
        engine.finishOperation(rig);
        assertEquals(2, rig.log.stream().filter("sweep"::equals).count());
        assertEquals(List.of(), rig.problems);
    }

    // ---- data ----

    @Test
    void withoutADataReloaderTheFutureFailsIntact() {
        var problem = dataFailure();
        assertEquals(Step.DATA, problem.step());
        assertEquals(Left.INTACT, problem.left());
    }

    @Test
    void aFailedDataReloadIsIntactAndTheCommandsAreStillSent() throws Exception {
        for (var how : List.of("throws", "fails", "known")) {
            var known = new EngineException(Step.DATA, EngineRig.ID, Left.INTACT, Optional.empty(), List.of(), "boom", null);
            rig.data = Optional.of(reloader(false, () -> switch (how) {
                case "throws" -> throw new IllegalStateException("boom");
                case "fails" -> CompletableFuture.failedFuture(new CompletionException(new IllegalStateException("boom")));
                default -> CompletableFuture.failedFuture(known);
            }));
            var problem = dataFailure();
            assertEquals(Left.INTACT, problem.left());
            assertTrue(problem.getMessage().contains("boom"));
        }
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        assertThrows(ExecutionException.class, () -> engine.dataReload(rig).get());
        assertEquals(7, engine.finishOperation(rig).resent());
    }

    @Test
    void aDataReloadSendsTheCommandsItself() throws Exception {
        rig.data = Optional.of(reloader(true, () -> CompletableFuture.completedFuture(List.of(new CleanCount("recipes", 1)))));
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        assertEquals(1, engine.dataReload(rig).get().size());
        assertEquals(List.of(Path.of("running.jar")), reloadedJars, "nobody runs from it now");
        assertEquals(0, engine.finishOperation(rig).resent());
        assertFalse(rig.log.contains("resend"));
        assertTrue(rig.log.contains("settle"));
    }

    @Test
    void theDataReloaderHearsOfEachJarBeforeItsPluginIsTakenDown() throws Exception {
        var told = new ArrayList<String>();
        rig.data = Optional.of(new DataReloader() {
            @Override
            public CompletableFuture<List<CleanCount>> reload(StepRecorder rec, Collection<Path> jars) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void takenDown(Path jar) {
                told.add(jar + " " + rig.log);
            }

            @Override
            public boolean resentByServer() {
                return false;
            }
        });
        rig.plugin(true);
        rig.engine().unload(EngineRig.ID, rig);
        assertEquals(List.of("running.jar [find, begin operation]"), told);
    }

    @Test
    void aJarThatAPluginRunsFromAgainIsNotLetGo() throws Exception {
        rig.data = Optional.of(reloader(true, () -> CompletableFuture.completedFuture(List.of())));
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        rig.running.add(Path.of("running.jar"));
        engine.dataReload(rig).get();
        assertEquals(List.of(), reloadedJars);
    }

    @Test
    void aReloadThatFailedAfterTheServerSentTheCommandsIsNotFollowedByAnotherResend() throws Exception {
        rig.data = Optional.of(reloader(true, () -> CompletableFuture.failedFuture(new IllegalStateException("late"))));
        rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        assertThrows(ExecutionException.class, () -> engine.dataReload(rig).get());
        assertEquals(0, engine.finishOperation(rig).resent());
    }

    private final List<Path> reloadedJars = new ArrayList<>();

    private DataReloader reloader(boolean resent, java.util.function.Supplier<CompletableFuture<List<CleanCount>>> answer) {
        return new DataReloader() {
            @Override
            public CompletableFuture<List<CleanCount>> reload(kr.hirest.plugman.core.platform.StepRecorder rec, java.util.Collection<Path> jars) {
                reloadedJars.addAll(jars);
                return answer.get();
            }

            @Override
            public boolean resentByServer() {
                return resent;
            }
        };
    }

    private EngineException dataFailure() {
        var failed = assertThrows(ExecutionException.class, () -> rig.engine().dataReload(rig).get());
        return assertInstanceOf(EngineException.class, failed.getCause());
    }

    // ---- order ----

    @Test
    void theOrderOfTheCleaningStepsIsTheDesigns() {
        var after = CleanOrder.after(CleanSteps.Mode.UNLOAD);
        assertEquals("residual-disable", after.getFirst());
        assertEquals("loaders", after.getLast());
        for (var pair : List.of(List.of("hidden-entities-capture", "commands"), List.of("tasks", "commands"), List.of("commands", "plugin-list"),
            List.of("permissions", "ledger"), List.of("recipes", "ledger"), List.of("providers", "plugin-list"), List.of("plugin-list", "dependency-tree"),
            List.of("residual-disable", "block-reload-flag"), List.of("permissions", "loaders"), List.of("mob-goals", "loaders"))) {
            assertTrue(after.indexOf(pair.getFirst()) < after.indexOf(pair.getLast()), pair.toString());
        }
        var disabled = new ArrayList<>(after);
        disabled.remove("plugin-list");
        assertEquals(disabled, CleanOrder.after(CleanSteps.Mode.DISABLE), "rule 8: everything but the list entry");
        assertEquals(after, CleanOrder.after(CleanSteps.Mode.FAILED_LOAD));
        assertEquals(disabled, CleanOrder.after(CleanSteps.Mode.FAILED_LOAD_LISTED));
        assertEquals(List.of("ui", "event-classes", "permission-objects"), CleanOrder.BEFORE);
    }

    @Test
    void stepsAreSortedAndAnyThatIsMissingUnknownOrDoubleIsRefused() {
        var a = named("a");
        var b = named("b");
        assertEquals(List.of(a, b), CleanOrder.sort(List.of("a", "b"), List.of(b, a)));
        assertThrows(IllegalStateException.class, () -> CleanOrder.sort(List.of("a", "b"), List.of(a)));
        assertThrows(IllegalStateException.class, () -> CleanOrder.sort(List.of("a"), List.of(a, b)));
        assertThrows(IllegalStateException.class, () -> CleanOrder.sort(List.of("a"), List.of(a, named("a"))));
    }

    private static CleanStep named(String name) {
        return new CleanStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void run(CleanRun run) {
            }
        };
    }

    private static void assertPlain(EngineException failed) {
        if (failed.getCause() != null) assertInstanceOf(PlainCause.class, failed.getCause());
        for (var late : failed.getSuppressed()) assertInstanceOf(PlainCause.class, late);
    }

    /** Scopes of a load go to the load rig, which checks plugin code; counts and the undo go to the engine rig. */
    record Both(EngineRig rig) implements kr.hirest.plugman.core.platform.StepRecorder {
        @Override
        public kr.hirest.plugman.core.platform.Scope enter(Step s, kr.hirest.plugman.core.model.PluginId id) {
            return rig.modes.isEmpty() ? rig.load.enter(s, id) : rig.enter(s, id);
        }

        @Override
        public kr.hirest.plugman.core.platform.Scope waiting(Step s, kr.hirest.plugman.core.model.PluginId id) {
            throw new UnsupportedOperationException("the server engines never wait");
        }

        @Override
        public kr.hirest.plugman.core.platform.Scope pluginCode(Step s, kr.hirest.plugman.core.model.PluginId id) {
            return rig.modes.isEmpty() ? rig.load.pluginCode(s, id) : rig.pluginCode(s, id);
        }

        @Override
        public void async(Step s, kr.hirest.plugman.core.model.PluginId id, long nanos) {
            throw new AssertionError();
        }

        @Override
        public void clean(String what, int n) {
            rig.clean(what, n);
        }
    }

    @Test
    void theOldInstanceIsHeldUntilFinishAndNotLonger() throws Exception {
        var plugin = rig.plugin(true);
        var engine = rig.engine();
        engine.unload(EngineRig.ID, rig);
        Plugin held = rig.state.taken().getFirst().target().plugin();
        assertEquals(System.identityHashCode(plugin), System.identityHashCode(held));
        engine.finishOperation(rig);
        assertEquals(1, rig.queued.size(), "one task holds it for one more tick");
        rig.tick();
        assertEquals(List.of(), rig.queued);
    }
}
