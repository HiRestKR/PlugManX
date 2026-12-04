package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.command.TestActor;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Failure;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.testkit.FakePlugin;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * From the preview to the result, with everything that comes in between.
 */
class UiOperationTest {
    private static final UiInputs FORCE = new UiInputs("", false, true);
    @TempDir
    Path root;
    private UiFixture x;

    @AfterEach
    void end() {
        if (x != null) {
            x.offMainAllowed = true;
            x.f.core.close();
        }
        CoreFixture.closeAll();
    }

    private void start(FakePlugin... plugins) throws Exception {
        x = UiFixture.start(root, plugins);
    }

    private static FakePlugin[] family(int users) {
        var plugins = new ArrayList<FakePlugin>();
        plugins.add(FakePlugin.of("Base"));
        for (var i = 0; i < users; i++) plugins.add(FakePlugin.of("U" + i).required("Base"));
        return plugins.toArray(FakePlugin[]::new);
    }

    private static NamedTextColor firstColour(Screen screen) {
        var first = screen.body().getFirst();
        while (first.color() == null) first = first.children().getFirst();
        return (NamedTextColor) first.color();
    }

    @Test
    void reloadFromTheConfirmationToTheResult() throws Exception {
        start(FakePlugin.of("A"));
        x.f.platform.install(FakePlugin.of("A").version("2"));
        x.preview("A", "다시 불러오기");
        var confirm = x.screen(ConfirmScreen.class);
        assertEquals("다시 불러오기 확인", x.title());
        assertEquals(List.of("내릴 순서: A", "올릴 순서: A", "파일: A 1.0 -> 2"), UiFixture.lines(confirm).subList(0, 3));
        assertTrue(UiFixture.lines(confirm).get(3).startsWith("주의: A: "), x.body());
        assertEquals(List.of("실행", "취소"), UiFixture.labels(confirm));
        assertEquals("1.0", x.f.platform.version("A"), "a look changes nothing");
        x.press("실행");
        x.finish();
        var lines = UiFixture.lines(x.screen(ResultScreen.class));
        assertEquals("작업 결과", x.title());
        assertEquals("다시 불러왔습니다: A 2", lines.getFirst());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("PlugManX ")), lines.toString());
        assertEquals(1, lines.stream().filter(line -> line.startsWith("PlugManX ")).count(), lines.toString());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("메모리: A 1.0: ")), lines.toString());
        assertTrue(lines.getLast().startsWith("보고서: reports/"), lines.toString());
        assertEquals(List.of("새로 고침", "목록으로", "닫기"), UiFixture.labels(x.screen()));
        assertEquals("", x.chat());
        assertEquals("[PlugMan] 작업 중: 다시 불러오기 A", x.f.console.getFirst());
        assertTrue(x.f.console.contains("[PlugMan] 다시 불러왔습니다: A 2"), x.f.console.toString());
        assertTrue(x.f.console.stream().anyMatch(line -> line.contains("보고서: ")));
        assertEquals(1, x.f.results.size());
        x.press("새로 고침");
        assertEquals(lines.getLast(), UiFixture.lines(x.screen(ResultScreen.class)).getLast());
        x.press("닫기");
        assertTrue(x.closed(UiFixture.ONE));
    }

    @Test
    void everyOperationButton() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.preview("A", "끄기");
        x.press("실행");
        x.finish();
        assertEquals("껐습니다: A", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
        x.preview("A (꺼짐)", "켜기");
        x.press("실행");
        x.finish();
        assertEquals("켰습니다: A", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
        x.preview("A", "내리기");
        x.press("취소");
        assertInstanceOf(DetailScreen.class, x.screen());
        x.press("내리기");
        x.press("실행");
        x.finish();
        assertEquals("내렸습니다: A", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
        assertEquals(PluginState.NOT_LOADED, x.f.platform.state("A"));
        x.preview("B", "다시 불러오기", new UiInputs("", true, false));
        assertTrue(x.screen(ConfirmScreen.class).yes().action() instanceof UiAction.Execute run && run.shown().options().data());
        x.preview("B", "끄기", new UiInputs("", true, true));
        assertTrue(x.screen(ConfirmScreen.class).yes().action() instanceof UiAction.Execute run && !run.shown().options().data()
            && run.shown().options().force(), "data is for reload only");
    }

    @Test
    void planningShowsANoticeThatCanBeCancelled() throws Exception {
        start(FakePlugin.of("A"));
        x.open();
        x.press("A");
        x.send(UiFixture.ONE, "다시 불러오기", UiInputs.NONE);
        x.f.tasks.tick();
        assertEquals("계산 중", x.title());
        assertEquals(List.of("취소"), UiFixture.labels(x.screen()));
        x.press("취소");
        assertInstanceOf(DetailScreen.class, x.screen(), "the plan that came later is ignored");
        x.press("다시 불러오기");
        assertInstanceOf(ConfirmScreen.class, x.screen());
    }

    @Test
    void aRefusedPlanIsANotice() throws Exception {
        start(family(1));
        x.preview("Base", "내리기");
        assertEquals("실행할 수 없음", x.title());
        assertEquals("사용 중인 플러그인이 있습니다: U0. 함께 내리려면 --force", x.body());
        assertEquals(List.of("뒤로"), UiFixture.labels(x.screen(NoticeScreen.class)));
        x.press("뒤로");
        x.press("내리기", FORCE);
        x.press("실행");
        x.finish();
        assertTrue(x.body().contains("함께 처리: U0"), x.body());
    }

    @Test
    void theConfirmationSaysThatWorldGuardComesAlong() throws Exception {
        start(FakePlugin.of("WorldGuard"), FakePlugin.of("A").finding(Feature.WORLDGUARD_FLAGS, Support.FORCE_ONLY, "x"));
        x.preview("A", "다시 불러오기");
        assertTrue(UiFixture.lines(x.screen(ConfirmScreen.class)).stream().anyMatch(line -> line.contains("A 때문에 WorldGuard도 함께 다시 불러옵니다")), x.body());
        x.press("실행");
        x.finish();
        assertTrue(x.f.results.getFirst().contains("plugin=A ok=true"), x.f.results.toString());
        assertTrue(x.body().contains("함께 처리: WorldGuard"), x.body());
    }

    @Test
    void findingsRisksAndSkipsAreCut() throws Exception {
        var plugin = FakePlugin.of("A");
        for (var i = 0; i < 20; i++) plugin = plugin.finding(Feature.OWN_THREADS, Support.WORKS, i + " &c§c<red> " + "e".repeat(400));
        start(plugin);
        x.preview("A", "다시 불러오기");
        var lines = UiFixture.lines(x.screen(ConfirmScreen.class));
        assertEquals(12, lines.stream().filter(line -> line.startsWith("- A ")).count(), lines.toString());
        assertEquals("외 8줄, 보고서 참고", lines.get(lines.indexOf(lines.stream().filter(line -> line.startsWith("- A ")).reduce((a, b) -> b).orElseThrow()) + 1));
        for (var line : lines) assertTrue(line.length() < 260 && !line.contains("\n") && !line.contains("§"), line);
        assertTrue(x.body().contains("(0 &c&c<red> eee"));
    }

    @Test
    void manyMembersAreRedAndRunOnlyFromTheConfirmation() throws Exception {
        start(family(10));
        x.preview("Base", "다시 불러오기");
        assertEquals("플러그인 11개를 함께 처리합니다.", UiFixture.lines(x.screen(ConfirmScreen.class)).getFirst());
        assertEquals(NamedTextColor.RED, firstColour(x.screen()));
        assertEquals(List.of(), x.f.results);
        x.press("실행");
        x.finish();
        assertTrue(x.f.results.getFirst().contains("ok=true"), x.f.results.toString());
    }

    @Test
    void tenMembersNeedNoWarning() throws Exception {
        start(family(9));
        x.preview("Base", "다시 불러오기");
        assertFalse(x.body().contains("함께 처리합니다"), x.body());
    }

    @Test
    void anotherPlanIsShownInsteadOfRun() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "다시 불러오기");
        x.f.platform.install(FakePlugin.of("A").version("2.22"));
        x.press("실행");
        x.finish();
        var lines = UiFixture.lines(x.screen(ConfirmScreen.class));
        assertEquals("상황이 바뀌어 다시 계산했습니다.", lines.getFirst());
        assertTrue(lines.contains("파일: A 1.0 -> 2.22"), lines.toString());
        assertEquals("1.0", x.f.platform.version("A"));
        assertEquals(List.of(), x.f.results);
        assertEquals(List.of(), x.f.console);
        x.press("실행");
        x.finish();
        assertEquals("2.22", x.f.platform.version("A"));
    }

    @Test
    void anotherPlanAfterThePlayerLeftTheScreenGoesToTheChat() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.preview("B", "다시 불러오기");
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.tasks.runUntilIdle();
        x.press("실행");
        x.press("닫기");
        x.f.platform.install(FakePlugin.of("B").version("3.33"));
        release("A");
        x.finish();
        assertTrue(x.closed(UiFixture.ONE));
        assertTrue(x.chat().contains("그 사이 상황이 바뀌었습니다. 다시 실행하세요."), x.chat());
        assertFalse(x.f.results.stream().anyMatch(line -> line.contains("plugin=B")));
    }

    private void release(String plugin) {
        x.f.platform.engine().releasePrepare(plugin);
        x.f.tasks.runUntilIdle();
    }

    @Test
    void theQueueSaysItsPlace_thenItRuns() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.tasks.runUntilIdle();
        x.preview("B", "다시 불러오기");
        x.press("실행");
        assertEquals("작업 중", x.title());
        assertEquals("앞선 작업 1개가 끝나면 시작합니다: 다시 불러오기 B", x.body());
        assertEquals(List.of("닫기"), UiFixture.labels(x.screen()));
        x.open();
        assertEquals("작업 중", x.title(), "the screens stay at the operation");
        x.f.platform.engine().holdPrepare("B");
        release("A");
        assertEquals("다시 불러오기 B", x.body(), "it runs now");
        x.ui.click(UiFixture.ONE, 1, 0, UiInputs.NONE);
        x.f.tasks.runUntilIdle();
        assertEquals("작업 중", x.title(), "also for an old screen");
        assertEquals(List.of("닫기"), UiFixture.labels(x.screen(NoticeScreen.class)));
        x.press("닫기");
        assertTrue(x.closed(UiFixture.ONE));
        assertTrue(x.chat().contains("작업이 끝나면 결과를 채팅으로 알립니다."), x.chat());
        x.open();
        release("B");
        x.finish();
        assertEquals("다시 불러왔습니다: B 1.0", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
    }

    @Test
    void closingTheNoticeSendsTheResultToTheChat() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "다시 불러오기");
        x.f.platform.engine().holdPrepare("A");
        x.press("실행");
        x.press("닫기");
        assertTrue(x.closed(UiFixture.ONE));
        assertEquals("[PlugMan] 작업이 끝나면 결과를 채팅으로 알립니다.", x.chat());
        release("A");
        x.finish();
        assertTrue(x.closed(UiFixture.ONE), "no screen jumps up");
        assertTrue(x.chat().contains("[PlugMan] 다시 불러왔습니다: A 1.0") && x.chat().contains("[PlugMan] 보고서: "), x.chat());
    }

    @Test
    void openingAgainBringsTheResultBackToTheScreen() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "다시 불러오기");
        x.f.platform.engine().holdPrepare("A");
        x.press("실행");
        x.press("닫기");
        x.open();
        assertEquals("작업 중", x.title());
        release("A");
        x.finish();
        assertInstanceOf(ResultScreen.class, x.screen());
    }

    @Test
    void thePlayerLeft_theConsoleIsTold() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "다시 불러오기");
        x.f.platform.engine().holdPrepare("A");
        x.press("실행");
        x.online.remove(UiFixture.ONE);
        x.ui.quit(UiFixture.ONE);
        x.f.platform.fakeScreens().close(UiFixture.ONE);
        release("A");
        x.finish();
        assertTrue(x.closed(UiFixture.ONE));
        assertEquals("", x.chat());
        assertTrue(x.f.console.contains("[PlugMan] 다시 불러왔습니다: A 1.0"));
        assertEquals(1, x.f.core.reports().last(5).size());
        x.join(UiFixture.ONE, "plugman.admin");
        x.open();
        assertInstanceOf(ListScreen.class, x.screen());
    }

    @Test
    void rolledBackIsYellow_failedRollbackIsRed() throws Exception {
        start(FakePlugin.of("A"));
        x.f.platform.install(FakePlugin.of("A").version("2"));
        x.f.platform.engine().failOn(Step.ENABLE, "A").version("2");
        x.preview("A", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertTrue(x.body().startsWith("A: 새 파일이 실패해 이전 파일로 되돌렸습니다."), x.body());
        assertEquals(NamedTextColor.YELLOW, firstColour(x.screen(ResultScreen.class)));
        assertTrue(x.body().contains("되돌린 플러그인: A") && x.body().contains("켜기 단계에서 실패: A - "), x.body());
        x.f.platform.engine().failOn(Step.ENABLE, "A").always();
        x.preview("A", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertTrue(x.body().startsWith("A: 되돌리기도 실패했습니다. 내려간 플러그인: A"), x.body());
        assertEquals(NamedTextColor.RED, firstColour(x.screen()));
        assertFalse(x.body().contains("\n내려간 플러그인"), "named once: " + x.body());
    }

    @Test
    void whenOnlyADependentStaysDownTheOthersAreNamedAsRestored() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B").required("A"));
        x.f.platform.engine().failOn(Step.ENABLE, "B").always();
        x.preview("A", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertTrue(x.body().startsWith("일부를 되돌리지 못했습니다. 되돌린 플러그인: A. 내려간 플러그인: B"), x.body());
        assertEquals(NamedTextColor.RED, firstColour(x.screen()));
        assertEquals(1, x.body().split("되돌린 플러그인", -1).length - 1, x.body());
        assertEquals(1, x.body().split("내려간 플러그인", -1).length - 1, x.body());
    }

    @Test
    void failedIsRed_stuckIsNamed() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.f.platform.engine().failOn(Step.CLEAN, "A").left(Left.DISABLED_LISTED);
        x.preview("A", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertTrue(x.body().startsWith("다시 불러오지 못했습니다: A"), x.body());
        assertEquals(NamedTextColor.RED, firstColour(x.screen(ResultScreen.class)));
        x.f.platform.engine().failOn(Step.CLEAN, "B").left(Left.DISABLED_LISTED).always();
        x.preview("B", "다시 불러오기");
        x.press("실행");
        x.finish();
        assertTrue(x.body().contains("내리지 못한 플러그인: B. 서버를 다시 시작하세요."), x.body());
    }

    private void lastResult(Result result) throws Exception {
        var id = new PluginId("A");
        var plan = new Plan(Op.RELOAD, List.of(id), false, new OpOptions(false, false, DependentsMode.LINKED), List.of(id), List.of(id), Map.of(),
            List.of(), List.of(), List.of(), Optional.empty(), "f");
        x.f.core.reports().write(plan, result);
        x.open();
        x.press("A");
        x.press("마지막 결과");
    }

    private Result result(Outcome outcome, List<Failure> failures, List<String> residues, List<StepTiming> timings) {
        return new Result(Op.RELOAD, false, Map.of(new PluginId("A"), outcome), List.of(), false, failures, timings, List.of(), residues, List.of(), 0, 0,
            x.f.platform.clock().instant());
    }

    @Test
    void longResultsAreCut() throws Exception {
        start(FakePlugin.of("A"));
        var id = new PluginId("A");
        var text = "§c&c<red>\n" + "r".repeat(400);
        var mine = IntStream.range(0, 15).mapToObj(i -> "own " + i + text).toList();
        var all = new ArrayList<>(IntStream.range(0, 14).mapToObj(i -> "other " + i + text).toList());
        all.addAll(mine);
        var timings = IntStream.range(0, 20).mapToObj(i -> new StepTiming(Step.CLEAN, id, i * 100_000L, 0, 0, 0, 0, false)).toList();
        lastResult(result(Outcome.DOWN, List.of(new Failure(Step.CLEAN, id, text, mine, Optional.empty())), all, timings));
        var lines = UiFixture.lines(x.screen(ResultScreen.class));
        assertEquals(12, lines.stream().filter(line -> line.startsWith("남음: own ")).count(), lines.toString());
        assertEquals(12, lines.stream().filter(line -> line.startsWith("남음: other ")).count());
        assertEquals(4, lines.stream().filter(line -> line.startsWith("정리 A: ")).count(), lines.toString());
        assertEquals(List.of("외 3줄, 보고서 참고", "외 15줄, 보고서 참고", "외 2줄, 보고서 참고"), lines.stream().filter(line -> line.startsWith("외 ")).toList());
        for (var line : lines) assertTrue(line.length() < 260 && !line.contains("\n") && !line.contains("§"), line);
    }

    @Test
    void aCancelledOperationIsAResult() throws Exception {
        start(FakePlugin.of("A"));
        lastResult(result(Outcome.UNTOUCHED, List.of(new Failure(Step.PLAN, new PluginId("A"),
            x.f.core.messages().plain(MessageKey.ERROR_CANCELLED), List.of(), Optional.empty())), List.of(), List.of()));
        assertEquals("작업을 취소했습니다. 바뀐 것은 없습니다.", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
        assertEquals(2, x.screen().body().size(), x.body());
    }

    @Test
    void aWithdrawnRequestIsANotice() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.preview("B", "끄기");
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.tasks.runUntilIdle();
        x.press("실행");
        var entry = ((Deque<?>) UiFixture.field(UiFixture.field(x.f.core.launcher(), "requests"), "waiting")).getFirst();
        x.f.tasks.callMain(() -> ((CompletableFuture<?>) UiFixture.field(entry, "result")).cancel(false));
        x.f.tasks.runUntilIdle();
        assertEquals("작업을 취소했습니다. 바뀐 것은 없습니다.", x.body());
        x.press("뒤로");
        assertInstanceOf(DetailScreen.class, x.screen());
        release("A");
    }

    @Test
    void aRefusalAfterTheStartIsAResult() throws Exception {
        start(FakePlugin.of("A"));
        x.preview("A", "내리기");
        x.f.platform.hooks().refuse("A", Reason.of(MessageKey.UNLOAD_GENTLE_FAILED, "A"));
        x.press("실행");
        x.finish();
        assertEquals(List.of("플러그인이 내리기를 거부했습니다: A"), UiFixture.lines(x.screen(ResultScreen.class)));
        x.press("새로 고침");
        assertEquals(List.of("플러그인이 내리기를 거부했습니다: A"), UiFixture.lines(x.screen(ResultScreen.class)), "there is no report");
    }

    @Test
    void thePluginIsGoneAtTheTurn() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.run(TestActor.admin(), "unload B");
        x.f.tasks.runUntilIdle();
        x.preview("B", "다시 불러오기");
        x.press("실행");
        release("A");
        x.finish();
        assertTrue(x.body().contains("플러그인이 없어졌습니다: B"), x.body());
        assertInstanceOf(ListScreen.class, x.screen());
    }

    @Test
    void thePlanIsRefusedAtTheTurn() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.run(TestActor.admin(), "disable B");
        x.f.tasks.runUntilIdle();
        x.preview("B", "끄기");
        x.press("실행");
        release("A");
        x.finish();
        assertEquals("이미 꺼져 있습니다: B", x.body());
        assertEquals("실행할 수 없음", x.title());
        x.press("뒤로");
        assertTrue(UiFixture.labels(x.screen(DetailScreen.class)).contains("켜기"));
    }

    @Test
    void aFullQueueRefuses() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.preview("B", "끄기");
        x.f.platform.engine().holdPrepare("A");
        for (var i = 0; i < 17; i++) x.f.run(TestActor.admin(), "reload A");
        x.press("실행");
        assertTrue(x.body().contains("기다리는 작업이 너무 많습니다"), x.body());
        x.f.platform.engine().releasePrepare("A");
        x.f.tasks.runUntilIdle();
    }

    @Test
    void theEndOfPlugManXClosesTheScreensAndTellsHowItEnds() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.join(UiFixture.TWO, "plugman.gui");
        x.open(UiFixture.TWO);
        x.preview("A", "다시 불러오기");
        x.f.platform.engine().quiet("A", false, false, false, false).mayLoadUnquiet();
        x.send(UiFixture.ONE, "실행", UiInputs.NONE);
        x.untilDown("A");
        x.f.tasks.callMain(() -> {
            x.f.core.close();
            return null;
        });
        assertTrue(x.closed(UiFixture.ONE) && x.closed(UiFixture.TWO));
        assertEquals("[PlugMan] 화면을 닫았습니다. /plugman gui로 다시 여세요.", String.join("", x.chat.get(UiFixture.TWO)));
        assertTrue(x.chat().contains("[PlugMan] 다시 불러왔습니다: A"), x.chat());
        assertTrue(x.f.console.getLast().contains("보고서: "), x.f.console.toString());
        x.f.tasks.runUntilIdle();
        assertTrue(x.closed(UiFixture.ONE), "nothing is shown after the end");
        x.f.tasks.callMain(() -> {
            assertFalse(x.ui.open(UiFixture.ONE));
            return null;
        });
        x.ui.click(UiFixture.ONE, 1, 1, UiInputs.NONE);
        assertTrue(x.closed(UiFixture.ONE));
    }

    @Test
    void whatWaitsAtTheEndIsRefusedInTheChat() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        x.f.platform.engine().holdPrepare("A");
        x.f.run(TestActor.admin(), "reload A");
        x.f.tasks.runUntilIdle();
        x.preview("B", "끄기");
        x.press("실행");
        x.f.tasks.callMain(() -> {
            x.f.core.close();
            return null;
        });
        assertTrue(x.chat().contains("서버가 종료되는 중입니다."), x.chat());
        assertEquals(PluginState.ENABLED, x.f.platform.state("B"));
        x.f.platform.engine().releasePrepare("A");
        x.f.tasks.runUntilIdle();
    }
}
