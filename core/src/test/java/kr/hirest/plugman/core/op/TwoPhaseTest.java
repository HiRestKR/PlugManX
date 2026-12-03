package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.CleanCount;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.FinishReport;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.PreparedJar;
import kr.hirest.plugman.core.platform.StepRecorder;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bundles that load in two phases (K30). The fake engine refuses a begun plugin that outlives its tick, is unloaded like
 * a running one or is not quiet before the next load.
 */
class TwoPhaseTest {
    private static final PluginId A = new PluginId("A");
    private static final PluginId B = new PluginId("B");
    private static final PluginId C = new PluginId("C");
    private static final PluginId X = new PluginId("X");

    @TempDir
    Path root;
    private OpsFixture f;
    private FakePlugin[] plugins;

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private void start(FakePlugin... running) {
        start(Map.of(), running);
    }

    private void start(Map<String, Function<Object[], Object>> overrides, FakePlugin... running) {
        plugins = running;
        f = new OpsFixture(root, false, overrides, running);
    }

    private void chain() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("B"));
        captureAll();
    }

    private void captureAll() throws Exception {
        for (var plugin : plugins) f.capture(plugin.name());
    }

    private Map<PluginId, Path> updates() {
        var jars = new LinkedHashMap<PluginId, Path>();
        for (var plugin : plugins) jars.put(plugin.id(), f.platform.installUpdate(plugin.version("2.0")));
        return jars;
    }

    private Result reload() throws Exception {
        return f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), names()));
    }

    private Result reload(String target) throws Exception {
        return f.run(f.targets(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), names()), target));
    }

    private String[] names() {
        return Arrays.stream(plugins).map(FakePlugin::name).toArray(String[]::new);
    }

    private List<String> calls() {
        return f.platform.log().lines("begin", "complete", "withdraw", "load", "unload", "disable");
    }

    private List<String> callsAfter(String line) {
        return calls().subList(calls().indexOf(line) + 1, calls().size());
    }

    private static Map<PluginId, Outcome> all(Outcome outcome, PluginId... ids) {
        return Arrays.stream(ids).collect(Collectors.toMap(id -> id, id -> outcome));
    }

    private Map<String, Outcome> outcomes(Result result) {
        return result.outcomes().entrySet().stream().collect(Collectors.toMap(entry -> entry.getKey().name(), Map.Entry::getValue));
    }

    private static List<String> failed(Result result) {
        return result.failures().stream().map(failure -> failure.id().name()).toList();
    }

    // ---- up ----

    @Test
    void everyMemberIsBegunBeforeTheFirstIsEnabledAndAllOfItInOneTick() throws Exception {
        chain();
        var ticks = new ArrayList<Long>();
        for (var name : names()) {
            f.engine.during(Step.LOAD, name, () -> ticks.add(f.tasks.tickNumber()));
            f.engine.during(Step.ENABLE, name, () -> ticks.add(f.tasks.tickNumber()));
        }
        var result = reload();
        assertTrue(result.success());
        assertEquals(List.of("begin A 2.0", "begin B 2.0", "begin C 2.0", "complete A", "complete B", "complete C"), callsAfter("unload A"));
        assertEquals(6, ticks.size());
        assertEquals(1, Set.copyOf(ticks).size());
        assertEquals(all(Outcome.DONE, A, B, C), result.outcomes());
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=A,B,C ok=true rolledBack=false ms=0"), f.lines);
    }

    @Test
    void aMemberAloneIsLoadedAtOnce() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.failOn(Step.ENABLE, "A").version("2.0");
        assertEquals(all(Outcome.RESTORED, A), reload().outcomes());
        assertEquals(List.of("unload A", "load A 2.0", "load A 1.0"), calls());
    }

    @Test
    void anEngineThatIsNotStagedLoadsOneAfterTheOther() throws Exception {
        chain();
        f.engine.staged(false);
        assertTrue(reload().success());
        assertEquals(List.of("load A 2.0", "load B 2.0", "load C 2.0"), callsAfter("unload A"));
    }

    @ParameterizedTest
    @CsvSource({"A,", "B,withdraw A", "C,withdraw B;withdraw A"})
    void aBeginThatFailsTakesTheBegunOnesDownInReverseAndRestoresInTwoPhases(String failing, String withdrawn) throws Exception {
        chain();
        f.engine.failOn(Step.LOAD, failing).version("2.0");
        var result = reload();
        var after = new ArrayList<>(withdrawn == null ? List.<String>of() : List.of(withdrawn.split(";")));
        after.addAll(List.of("begin A 1.0", "begin B 1.0", "begin C 1.0", "complete A", "complete B", "complete C"));
        assertEquals(after, callsAfter("begin " + failing + " 2.0"));
        restored(result, failing, Step.LOAD);
    }

    @ParameterizedTest
    @CsvSource({"A,withdraw C;withdraw B", "B,withdraw C;unload A", "C,unload B;unload A"})
    void aCompleteThatFailsTakesTheBegunOnesDownFirstAndTheEnabledOnesLater(String failing, String down) throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, failing).version("2.0");
        var result = reload();
        var after = new ArrayList<>(List.of(down.split(";")));
        after.addAll(List.of("begin A 1.0", "begin B 1.0", "begin C 1.0", "complete A", "complete B", "complete C"));
        var log = f.platform.log().lines("begin", "complete", "withdraw", "unload");
        assertEquals(after, log.subList(log.indexOf("complete " + failing) + 1, log.size()));
        restored(result, failing, Step.ENABLE);
    }

    private void restored(Result result, String failing, Step step) {
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        assertEquals(all(Outcome.RESTORED, A, B, C), result.outcomes());
        assertEquals(List.of(failing), failed(result));
        assertEquals(step, result.failures().getFirst().step());
        for (var name : names()) assertEquals("1.0", f.platform.version(name));
        assertEquals(1, f.engine.finishes());
    }

    @Test
    void aWithdrawnPluginMustBeQuietBeforeTheOldOneLoads() throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "A").version("2.0");
        f.engine.quiet("C", true, false, false, true);
        assertEquals(all(Outcome.RESTORED, A, B, C), reload().outcomes());
        var log = f.platform.log().lines("withdraw", "quiet", "begin");
        assertEquals(List.of("quiet C", "quiet C", "quiet C"),
            log.subList(log.indexOf("withdraw C"), log.indexOf("begin A 1.0")).stream().filter("quiet C"::equals).toList());
    }

    @Test
    void theTicketsOfWithdrawnPluginsAreTrackedAndTheirCountsAreInTheResult() throws Exception {
        chain();
        f.engine.failOn(Step.LOAD, "B").version("2.0");
        f.engine.cleans("A", new CleanCount("listeners", 3));
        var result = reload();
        assertEquals(6, result.cleaned().stream().filter(count -> count.what().equals("listeners")).mapToInt(CleanCount::count).sum());
        assertEquals(2, f.tracked.stream().filter(ticket -> ticket.id().equals(A)).count());
        assertEquals(1, f.tracked.stream().filter(ticket -> ticket.id().equals(A) && ticket.version().equals("2.0")).count());
    }

    @Test
    void anEntryThatAWithdrawLeavesIsRemovedBeforeTheOldOneLoads() throws Exception {
        chain();
        f.engine.failOn(Step.LOAD, "C").version("2.0");
        f.engine.failOn(Step.CLEAN, "B").version("2.0").left(Left.DISABLED_LISTED);
        var result = reload();
        assertEquals(all(Outcome.RESTORED, A, B, C), result.outcomes());
        assertEquals(List.of("withdraw B", "unload B", "withdraw A", "begin A 1.0"), callsAfter("begin C 2.0").subList(0, 4));
    }

    @Test
    void aWithdrawThatLeavesThePluginAsItIsMakesItStuckAndNothingElse() throws Exception {
        chain();
        f.engine.failOn(Step.LOAD, "C").version("2.0");
        f.engine.failOn(Step.CLEAN, "B").version("2.0").left(Left.INTACT);
        f.engine.failOn(Step.CLEAN, "B").version("2.0");
        var result = reload();
        assertEquals(Outcome.STUCK, result.outcomes().get(B));
        assertEquals(Outcome.DOWN, result.outcomes().get(C));
    }

    @Test
    void aDefectInCompleteLeavesADeadEntryThatIsRemoved() throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "B").version("2.0").unchecked(new IllegalStateException("defect"));
        var result = reload();
        assertEquals(all(Outcome.RESTORED, A, B, C), result.outcomes());
        assertTrue(callsAfter("complete B").containsAll(List.of("withdraw C", "unload A", "unload B")));
    }

    @Test
    void aMemberThatWasDisabledBeforeIsDisabledAgainWhenItWasOnlyBegun() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.disabled(FakePlugin.of("X"));
        f.capture("A");
        f.engine.failOn(Step.ENABLE, "A");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "X"));
        assertTrue(calls().contains("withdraw X listed"));
        assertEquals(all(Outcome.RESTORED, A, X), result.outcomes());
        assertTrue(result.rolledBack());
        assertEquals(PluginState.DISABLED, f.platform.state("X"));
    }

    @Test
    void aDisabledMemberWhoseOwnBeginFailsIsDownAsBefore() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.disabled(FakePlugin.of("X"));
        f.capture("A");
        f.engine.failOn(Step.LOAD, "X");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "X"));
        assertEquals(Map.of(A, Outcome.RESTORED, X, Outcome.DOWN), result.outcomes());
    }

    @Test
    void onlyACompletedPluginIsRecordedAsEnabledAndCountsAsLoaded() throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "A").always();
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.WITH_DATA, false, updates(), names()));
        assertEquals(all(Outcome.DOWN, A, B, C), result.outcomes());
        assertEquals(List.of(), f.platform.log().lines("data"));
        assertEquals(List.of(), f.platform.order());
    }

    @Test
    void aDefectOfTheMachineBetweenThePhasesLeavesNothingBegun() throws Exception {
        var self = new OpsFixture[1];
        start(Map.of("complete", args -> {
            try {
                var loaded = self[0].engine.complete((PluginId) args[0], (StepRecorder) args[1]);
                self[0].nanosBoom.set(true);
                return loaded;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }), FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("B"));
        self[0] = f;
        var result = reload();
        assertFalse(result.success());
        assertEquals(List.of("withdraw C", "withdraw B"), callsAfter("complete A"));
        assertEquals(all(Outcome.DOWN, A, B, C), result.outcomes());
    }

    @Test
    void aBeginThatThrowsAnythingElseIsAFailureOfThatPlugin() throws Exception {
        var self = new OpsFixture[1];
        start(Map.of("begin", args -> {
            var jar = (PreparedJar) args[0];
            if (jar.descriptor().id().equals(B)) {
                self[0].engine.discard(jar);
                throw new NoClassDefFoundError("gone");
            }
            try {
                self[0].engine.begin(jar, OpsFixture.PLAIN, (StepRecorder) args[2]);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return null;
        }), FakePlugin.of("A"), FakePlugin.of("B").required("A"));
        self[0] = f;
        captureAll();
        var result = reload();
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.DOWN), result.outcomes(), "B is the culprit and its old jar fails as well");
        assertEquals(List.of("begin A 2.0", "withdraw A", "begin A 1.0", "complete A"), callsAfter("unload A"));
    }

    @Test
    void whatTheEngineStillHeldAtItsFinishIsAResidue() throws Exception {
        chain();
        f.engine.finishReport(new FinishReport(List.of(), 0, 0, List.of("A was still begun")));
        assertTrue(reload().residues().contains("A was still begun"));
    }

    // ---- rollback ----

    private void users(Step step) throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").optional("A"), FakePlugin.of("C"), FakePlugin.of("D").required("A"),
            FakePlugin.of("E"), FakePlugin.of("G").optional("B"), FakePlugin.of("Z"));
        captureAll();
        f.users = id -> id.equals(A) ? Set.of(C) : Set.of();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        f.engine.failOn(step, "A").version("1.0");
    }

    @Test
    void whenAnOldVersionCannotBeEnabledItsUsersAreTakenBackAndThoseThatDoNotRequireItComeInASecondRound() throws Exception {
        users(Step.ENABLE);
        var result = reload("Z");
        assertEquals(Map.of("A", Outcome.DOWN, "B", Outcome.RESTORED, "C", Outcome.RESTORED, "D", Outcome.DOWN, "E", Outcome.RESTORED, "G", Outcome.RESTORED,
            "Z", Outcome.RESTORED), outcomes(result));
        assertEquals(List.of("complete A", "withdraw G", "withdraw D", "withdraw C", "withdraw B", "complete E", "complete Z",
            "begin B 1.0", "begin C 1.0", "begin G 1.0", "complete B", "complete C", "complete G"), callsAfter("begin Z 1.0"));
        assertEquals(List.of("Z", "A", "D"), failed(result), "who came back in the end has no failure");
        assertEquals(dependencyDown("D", "A"), result.failures().getLast().message());
        assertFalse(result.rolledBack());
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=Z ok=false rolledBack=false ms=0"), f.lines);
    }

    @Test
    void theSecondRoundWaitsForTheWithdrawnPluginsToBeQuiet() throws Exception {
        users(Step.ENABLE);
        f.engine.quiet("B", true, true, false, false, true);
        assertEquals(Outcome.RESTORED, outcomes(reload("Z")).get("B"));
        var log = f.platform.log().lines("withdraw", "quiet", "begin");
        assertEquals(3, log.subList(log.lastIndexOf("withdraw B"), log.lastIndexOf("begin B 1.0")).stream().filter("quiet B"::equals).count());
    }

    @Test
    void theSecondRoundWaitsForTheFailedPluginToBeQuiet() throws Exception {
        users(Step.ENABLE);
        f.engine.quiet("A", true, true, false, false, true);
        assertEquals(Outcome.RESTORED, outcomes(reload("Z")).get("B"));
        var log = f.platform.log().lines("complete", "quiet", "begin");
        assertEquals(3, log.subList(log.lastIndexOf("complete A"), log.lastIndexOf("begin B 1.0")).stream().filter("quiet A"::equals).count(), log.toString());
    }

    @Test
    void aUserOfAPluginThatFailsInTheSecondRoundComesBackInAThird() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").optional("A"), FakePlugin.of("G").optional("B"), FakePlugin.of("H").required("B"), FakePlugin.of("Z"));
        captureAll();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        f.engine.failOn(Step.ENABLE, "A").version("1.0");
        f.engine.failOn(Step.ENABLE, "B").version("1.0");
        f.engine.quiet("B", true, true, true, false, false, true);
        var result = reload("Z");
        assertEquals(Map.of("A", Outcome.DOWN, "B", Outcome.DOWN, "G", Outcome.RESTORED, "H", Outcome.DOWN, "Z", Outcome.RESTORED), outcomes(result));
        assertEquals(dependencyDown("H", "B"), result.failures().getLast().message());
        assertEquals(List.of("Z", "A", "B", "H"), failed(result), "who came back in the end has no failure");
        var log = f.platform.log().lines("complete", "quiet", "load", "begin");
        var third = log.subList(log.lastIndexOf("complete B"), log.size());
        assertEquals(3, third.stream().filter("quiet B"::equals).count(), log.toString());
        assertTrue(third.indexOf("quiet B") < third.indexOf("load G 1.0"), log.toString());
    }

    @Test
    void aChainOfUsersThatAllFailEndsWithOneRoundForEach() throws Exception {
        var plugins = new java.util.ArrayList<FakePlugin>(List.of(FakePlugin.of("Z"), FakePlugin.of("A0")));
        for (int i = 1; i < 6; i++) plugins.add(FakePlugin.of("A" + i).optional("A" + (i - 1)));
        start(plugins.toArray(FakePlugin[]::new));
        captureAll();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        for (int i = 0; i < 6; i++) f.engine.failOn(Step.ENABLE, "A" + i).version("1.0");
        var result = reload("Z");
        var outcomes = outcomes(result);
        for (int i = 0; i < 6; i++) assertEquals(Outcome.DOWN, outcomes.get("A" + i), "A" + i);
        assertEquals(Outcome.RESTORED, outcomes.get("Z"));
        assertEquals(List.of("Z", "A0", "A1", "A2", "A3", "A4", "A5"), failed(result));
    }

    @Test
    void aBundleOfFiveKeepsTheFourThatCameBack() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("A"), FakePlugin.of("D").required("B"), FakePlugin.of("E").required("C"));
        captureAll();
        f.engine.failOn(Step.ENABLE, "E").always();
        var result = reload();
        assertEquals(Map.of("A", Outcome.RESTORED, "B", Outcome.RESTORED, "C", Outcome.RESTORED, "D", Outcome.RESTORED, "E", Outcome.DOWN), outcomes(result));
        assertEquals(List.of("A", "B", "C", "D"), f.platform.order());
        assertFalse(result.success());
        assertFalse(result.rolledBack());
    }

    @Test
    void whoRequiresTheOneThatFailedIsDownWithItAlsoThroughAProvidedNameAndAChain() throws Exception {
        start(FakePlugin.of("A").provides("Api"), FakePlugin.of("B").required("Api"), FakePlugin.of("C").required("B"), FakePlugin.of("D").optional("C"), FakePlugin.of("Z"));
        captureAll();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        f.engine.failOn(Step.ENABLE, "A").version("1.0");
        var result = reload("Z");
        assertEquals(Map.of("A", Outcome.DOWN, "B", Outcome.DOWN, "C", Outcome.DOWN, "D", Outcome.RESTORED, "Z", Outcome.RESTORED), outcomes(result));
        var messages = result.failures().stream().collect(Collectors.toMap(failure -> failure.id().name(), Failure::message, (a, b) -> b));
        assertEquals(dependencyDown("B", "A"), messages.get("B"));
        assertEquals(dependencyDown("C", "B"), messages.get("C"));
    }

    @Test
    void aNameThatAnotherPluginAnswersToIsNotDown() throws Exception {
        start(FakePlugin.of("Api"), FakePlugin.of("A").provides("Extra"), FakePlugin.of("B").required("Api").optional("A"), FakePlugin.of("Z"));
        captureAll();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        f.engine.failOn(Step.ENABLE, "A").version("1.0");
        assertEquals(Map.of("Api", Outcome.RESTORED, "A", Outcome.DOWN, "B", Outcome.RESTORED, "Z", Outcome.RESTORED), outcomes(reload("Z")));
    }

    @Test
    void aMemberThatWasDisabledBeforeIsNoLessRestoredWhenAnotherStaysDown() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.disabled(FakePlugin.of("X"));
        captureAll();
        f.engine.failOn(Step.ENABLE, "B").always();
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A", "B", "X"));
        assertEquals(Map.of("A", Outcome.RESTORED, "B", Outcome.DOWN, "X", Outcome.RESTORED), outcomes(result));
        assertEquals(PluginState.DISABLED, f.platform.state("X"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStopBetweenTheRoundsLeavesWhatRunsAndNamesTheRest(boolean stopping) throws Exception {
        users(Step.ENABLE);
        f.engine.during(Step.ENABLE, "E", () -> List.of("B", "C", "G").forEach(f.engine::holdPrepare));
        var future = f.ops.run(f.targets(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), names()), "Z"));
        f.until(() -> calls().contains("complete E") && calls().contains("withdraw B") && calls().lastIndexOf("complete Z") > calls().indexOf("begin Z 1.0"));
        f.platform.stopping(stopping);
        f.tasks.callMain(() -> {
            f.ops.shutdown();
            return null;
        });
        f.tasks.runUntilIdle();
        var result = future.get();
        var outcomes = outcomes(result);
        assertEquals(Outcome.RESTORED, outcomes.get("E"));
        assertEquals(Outcome.RESTORED, outcomes.get("Z"));
        for (var name : List.of("A", "D", "B", "C", "G")) assertEquals(Outcome.DOWN, outcomes.get(name), name + " " + result.failures());
        assertEquals(1, result.failures().stream().filter(failure -> failure.id().equals(B)).count());
        assertEquals(1, f.engine.finishes());
        List.of("B", "C", "G").forEach(f.engine::releasePrepare);
        f.tasks.runUntilIdle();
    }

    @Test
    void whenAnOldVersionCannotBeBegunOnlyThePluginsThatRequireItGoDown() throws Exception {
        users(Step.LOAD);
        var result = reload("Z");
        assertEquals(Map.of("A", Outcome.DOWN, "B", Outcome.RESTORED, "C", Outcome.RESTORED, "D", Outcome.DOWN, "E", Outcome.RESTORED,
            "G", Outcome.RESTORED, "Z", Outcome.RESTORED), outcomes(result));
        assertFalse(calls().contains("begin D 1.0"));
    }

    @Test
    void aBegunUserOfAProvidedNameComesBackWithoutIt() throws Exception {
        start(FakePlugin.of("A").provides("Api"), FakePlugin.of("B").optional("Api"), FakePlugin.of("Z"));
        captureAll();
        f.engine.failOn(Step.LOAD, "Z").version("2.0");
        f.engine.failOn(Step.ENABLE, "A").version("1.0");
        assertEquals(Map.of("A", Outcome.DOWN, "B", Outcome.RESTORED, "Z", Outcome.RESTORED), outcomes(reload("Z")));
        assertEquals("load B 1.0", calls().getLast(), "one alone is loaded at once");
    }

    @Test
    void whenTheTargetCannotBeEnabledAgainTheOthersStayUpAndNothingIsStuck() throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "C").always();
        var result = reload();
        assertEquals(Map.of(A, Outcome.RESTORED, B, Outcome.RESTORED, C, Outcome.DOWN), result.outcomes());
        assertEquals(List.of("complete A", "complete B", "complete C"), callsAfter("begin C 1.0"));
    }

    @Test
    void theOldVersionsAreToldOfTheRollbackBeforeTheirOnLoad() throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "C").version("2.0");
        var seen = new ArrayList<String>();
        f.state.onClose = id -> seen.add("close after " + f.platform.log().lines("complete").size());
        reload();
        assertEquals(List.of("rolledBack A", "rolledBack B", "rolledBack C"), f.state.calls.stream().filter(call -> call.startsWith("rolledBack")).toList());
        assertEquals(List.of("close after 6"), seen, "what was handed over answers through both phases");
    }

    // ---- stopping ----

    @ParameterizedTest
    @EnumSource(value = Step.class, names = {"LOAD", "ENABLE"})
    void aStopFromInsideAPhaseEndsTheBundleWithNothingBegun(Step step) throws Exception {
        for (var stopping : List.of(true, false)) {
            chain2(stopping);
            f.engine.during(step, "B", () -> {
                f.platform.stopping(stopping);
                f.ops.shutdown();
            });
            var result = reload();
            assertEquals(all(Outcome.DONE, A, B, C), result.outcomes());
            assertFalse(f.ops.busy());
            if (stopping) clean();
        }
    }

    private void chain2(boolean first) throws Exception {
        plugins = new FakePlugin[]{FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C").required("B")};
        f = new OpsFixture(root.resolve(first ? "one" : "two"), plugins);
        captureAll();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aStopAfterAFailedPhaseFindsNothingBegun(boolean stopping) throws Exception {
        chain();
        f.engine.mayLoadUnquiet();
        f.engine.failOn(Step.ENABLE, "B").version("2.0");
        f.engine.quiet("C", true, false, false, false, false, false, false, false);
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, updates(), names()));
        f.until(() -> f.platform.log().lines("quiet").stream().filter("quiet C"::equals).count() == 3);
        f.platform.stopping(stopping);
        f.tasks.callMain(() -> {
            f.ops.shutdown();
            return null;
        });
        f.tasks.runUntilIdle();
        assertEquals(all(stopping ? Outcome.DOWN : Outcome.RESTORED, A, B, C), future.get().outcomes());
        assertEquals(1, f.engine.finishes());
    }

    @ParameterizedTest
    @EnumSource(value = Step.class, names = {"LOAD", "ENABLE"})
    void aStopFromInsideTheRollbackStillRestores(Step step) throws Exception {
        chain();
        f.engine.failOn(Step.ENABLE, "C").version("2.0");
        var stopped = new boolean[1];
        f.engine.during(Step.DISABLE, "C", () -> f.engine.during(Step.ENABLE, "B", () -> f.engine.during(step, "B", () -> {
            stopped[0] = true;
            f.ops.shutdown();
        })));
        assertEquals(all(Outcome.RESTORED, A, B, C), reload().outcomes());
        assertTrue(stopped[0]);
    }

    // ---- all ----

    @Test
    void inAnAllPlanEachBundleKeepsWhatCameBack() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C"), FakePlugin.of("D").required("C"));
        captureAll();
        var jars = updates();
        f.split = plan -> List.of(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A", "B"), f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "C", "D"));
        f.engine.failOn(Step.ENABLE, "B").always();
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, jars, names()));
        assertEquals(Map.of("A", Outcome.RESTORED, "B", Outcome.DOWN, "C", Outcome.DONE, "D", Outcome.DONE), outcomes(result));
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=all ok=false rolledBack=false ms=0"), f.lines);
    }

    @Test
    void everyBundleOfAnAllPlanHasItsOwnTwoPhases() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"), FakePlugin.of("C"), FakePlugin.of("D").required("C"));
        captureAll();
        var jars = updates();
        f.split = plan -> List.of(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "A", "B"), f.plan(Op.RELOAD, OpsFixture.PLAIN, false, jars, "C", "D"));
        f.engine.failOn(Step.ENABLE, "A").version("2.0");
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, true, jars, names()));
        assertEquals(Map.of("A", Outcome.RESTORED, "B", Outcome.RESTORED, "C", Outcome.DONE, "D", Outcome.DONE), outcomes(result));
        assertEquals(List.of("withdraw B", "begin A 1.0", "begin B 1.0", "complete A", "complete B", "unload D", "unload C", "begin C 2.0",
            "begin D 2.0", "complete C", "complete D"), callsAfter("complete A"));
        assertEquals(2, f.engine.finishes());
    }

    private String dependencyDown(String plugin, String dependency) {
        return f.messages.plain(MessageKey.FAILURE_DEPENDENCY_DOWN, plugin, dependency);
    }
}
