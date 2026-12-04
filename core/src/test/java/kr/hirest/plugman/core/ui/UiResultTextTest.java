package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Result;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.StepTiming;
import kr.hirest.plugman.core.testkit.FakePlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the screens say and in which colour: a short result, a list without gaps, the search count, white body text.
 */
class UiResultTextTest {
    private static final PluginId A = new PluginId("A");
    private static final long TENTH = 100_000L;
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

    private static StepTiming timing(Step step, long tenths, boolean pluginCode) {
        return new StepTiming(step, A, tenths * TENTH, 0, 0, 0, 0, pluginCode);
    }

    private List<String> resultOf(List<StepTiming> timings) throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"));
        var result = new Result(Op.RELOAD, true, Map.of(A, Outcome.DONE), List.of(), false, List.of(), timings, List.of(), List.of(), List.of(), 0, 0,
            x.f.platform.clock().instant());
        var plan = new Plan(Op.RELOAD, List.of(A), false, new OpOptions(false, false, DependentsMode.LINKED), List.of(A), List.of(A), Map.of(),
            List.of(), List.of(), List.of(), Optional.empty(), "f");
        x.f.core.reports().write(plan, result);
        x.open();
        x.press("A");
        x.press("마지막 결과");
        return UiFixture.lines(x.screen(ResultScreen.class));
    }

    /**
     * 20 timings: 8 of them show a time, one of them is plugin code, and the own time stays below 50 ms.
     */
    private static List<StepTiming> twenty() {
        var timings = new ArrayList<StepTiming>();
        timings.add(timing(Step.PREPARE, 0, false));
        timings.add(timing(Step.STATE_SAVE, 20, false));
        timings.add(timing(Step.CLEAN, 209, false));
        timings.add(timing(Step.DISABLE, 59, true));
        timings.add(timing(Step.DISABLE, 31, false));
        timings.add(timing(Step.VERIFY_CLEAN, 1, false));
        timings.add(timing(Step.LOAD, 105, false));
        timings.add(timing(Step.ENABLE, 70, false));
        timings.add(timing(Step.COMMANDS, 0, false));
        timings.add(timing(Step.FINISH, 12, false));
        IntStream.range(0, 10).forEach(i -> timings.add(timing(Step.TRACK, 0, i % 2 == 0)));
        return timings;
    }

    @Test
    void aSuccessWithTwentyTimingsIsShortAndHasOneTimeLine() throws Exception {
        var lines = resultOf(twenty());
        assertTrue(lines.size() <= 10, lines.toString());
        assertEquals("다시 불러왔습니다: A 1.0", lines.getFirst());
        assertEquals(List.of("PlugManX 44.8 ms, 플러그인 5.9 ms"), lines.stream().filter(line -> line.startsWith("PlugManX ")).toList());
        assertEquals("PlugManX 44.8 ms, 플러그인 5.9 ms", lines.get(1));
        assertEquals(List.of("정리 A: 20.9 ms", "불러오기 A: 10.5 ms", "켜기 A: 7.0 ms", "끄기 A (플러그인 코드): 5.9 ms", "외 4줄, 보고서 참고"),
            lines.subList(2, 7));
        for (var line : lines) {
            assertFalse(line.contains("0.0 ms"), line);
            assertFalse(line.contains("끄기는 서버 작업 포함"), line);
            assertFalse(line.startsWith("- "), line);
            assertFalse(line.contains("처리 시간이 50 ms를 넘었습니다"), line);
        }
        assertEquals(1, lines.stream().filter(line -> line.contains("PlugManX")).count());
    }

    @Test
    void fiveStepsFitWithoutAMoreLineAndTheSlowestComeFirst() throws Exception {
        var lines = resultOf(List.of(timing(Step.CLEAN, 10, false), timing(Step.LOAD, 50, false), timing(Step.ENABLE, 30, false),
            timing(Step.DISABLE, 20, false), timing(Step.FINISH, 40, false), timing(Step.PREPARE, 0, false)));
        assertEquals("PlugManX 15.0 ms, 플러그인 0.0 ms", lines.get(1));
        var steps = lines.stream().filter(line -> line.matches(".* A: \\d+\\.\\d ms")).toList();
        assertEquals(5, steps.size(), lines.toString());
        assertEquals(List.of("불러오기 A: 5.0 ms", "마무리 A: 4.0 ms", "켜기 A: 3.0 ms", "끄기 A: 2.0 ms", "정리 A: 1.0 ms"), steps);
        assertTrue(lines.stream().noneMatch(line -> line.startsWith("외 ")), lines.toString());
    }

    @Test
    void aSlowResultHasOneYellowTimeLineAndYellowSlowSteps() throws Exception {
        var lines = resultOf(List.of(timing(Step.CLEAN, 600, false), timing(Step.LOAD, 20, false)));
        assertEquals("PlugManX 62.0 ms (50 ms 넘음), 플러그인 0.0 ms", lines.get(1));
        assertEquals(List.of("정리 A: 60.0 ms", "불러오기 A: 2.0 ms"), lines.subList(2, 4));
        assertEquals(1, lines.stream().filter(line -> line.startsWith("PlugManX ")).count(), lines.toString());
        assertTrue(lines.stream().noneMatch(line -> line.contains("처리 시간이")), lines.toString());
        var body = x.screen(ResultScreen.class).body();
        assertEquals(NamedTextColor.YELLOW, colourOf(body.get(1)));
        assertEquals(NamedTextColor.YELLOW, colourOf(body.get(2)));
        assertEquals(NamedTextColor.WHITE, colourOf(body.get(3)));
    }

    @Test
    void theReportIsOneLineRelativeToTheDataFolder() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"));
        x.open();
        x.press("A");
        x.press("다시 불러오기");
        x.press("실행");
        x.finish();
        var lines = UiFixture.lines(x.screen(ResultScreen.class));
        var report = lines.getLast();
        assertTrue(report.matches("보고서: reports/\\d{4}-\\d{2}-\\d{2}/[^/ ]+-reload-A\\.txt"), report);
        assertEquals(1, lines.stream().filter(line -> line.startsWith("보고서")).count(), lines.toString());
        assertTrue(lines.size() <= 10, lines.toString());
        assertGrayFree(x.screen());
    }

    @Test
    void theListHasNoGapAndTheSearchSaysHowManyMatch() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("alpha"), FakePlugin.of("Alpine"), FakePlugin.of("beta"));
        x.open();
        var list = x.screen(ListScreen.class);
        assertEquals(1, list.body().size());
        assertEquals("전체 3, 켜짐 3, 꺼짐 0, 1/1쪽", UiFixture.lines(list).getFirst());
        assertGrayFree(list);
        x.press("검색", new UiInputs("alp", false, false));
        assertEquals(List.of("검색 결과 2개 (전체 3), 1/1쪽"), UiFixture.lines(x.screen(ListScreen.class)));
        x.press("검색", new UiInputs("zzz", false, false));
        assertEquals(List.of("검색 결과 0개 (전체 3), 1/1쪽", "검색 결과가 없습니다: zzz"), UiFixture.lines(x.screen(ListScreen.class)));
        assertGrayFree(x.screen());
        x.press("검색", new UiInputs("", false, false));
        assertEquals("전체 3, 켜짐 3, 꺼짐 0, 1/1쪽", UiFixture.lines(x.screen(ListScreen.class)).getFirst());
    }

    @Test
    void noBodyLineIsEmptyAndTheNoticeStaysUnderTheSummary() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"), FakePlugin.of("B"));
        x.open();
        x.f.ask("unload A");
        x.press("A");
        var list = x.screen(ListScreen.class);
        assertEquals(2, list.body().size(), UiFixture.lines(list).toString());
        assertTrue(UiFixture.lines(list).getLast().startsWith("플러그인이 없어졌습니다: A"), UiFixture.lines(list).toString());
        for (var line : list.body()) assertFalse(UiFixture.plain(line).isBlank());
        assertGrayFree(list);
    }

    /** Pixel width of a text in the vanilla default font. Holds only for the default texts. */
    private static int pixels(String text) {
        return text.codePoints().map(c -> {
            if (c >= 0xAC00 && c <= 0xD7A3) return 8;
            if (c == ' ' || "tI[]".indexOf(c) >= 0) return 4;
            if ("()fk*<>{}".indexOf(c) >= 0) return 5;
            if ("l`".indexOf(c) >= 0) return 3;
            if ("i!,.:;|'".indexOf(c) >= 0) return 2;
            if ("@~".indexOf(c) >= 0) return 7;
            return 6;
        }).sum();
    }

    @Test
    void theCheckBoxLabelsAreEquallyWideInThePixelFont() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"));
        x.open();
        x.press("A");
        var labels = x.screen(DetailScreen.class).toggles().stream().map(toggle -> UiFixture.plain(toggle.label())).toList();
        assertEquals(List.of("데이터도 다시 불러오기 (--data)", "검사를 무시하고 실행 (--force)"), labels);
        assertEquals(List.of(136, 135), labels.stream().map(UiResultTextTest::pixels).toList());
        assertTrue(Math.abs(pixels(labels.get(0)) - pixels(labels.get(1))) <= 2, labels.toString());
    }

    @Test
    void bodyTextIsNeverGrayOnAnyScreen() throws Exception {
        var server = CoreFixture.server(root, FakePlugin.of("Guard"), FakePlugin.of("A"));
        server.platform.protect("Guard").disabled(FakePlugin.of("Dead"));
        x = UiFixture.start(server);
        x.open();
        x.press("Guard (보호)");
        assertGrayFree(x.screen(DetailScreen.class));
        x.press("마지막 결과");
        assertGrayFree(x.screen());
        x.press("뒤로");
        x.press("A");
        x.press("마지막 결과");
        assertEquals("아직 결과가 없습니다.", UiFixture.lines(x.screen()).getFirst());
        assertGrayFree(x.screen());
        x.press("다시 불러오기");
        assertGrayFree(x.screen(ConfirmScreen.class));
        x.press("실행");
        assertGrayFree(x.screen());
        x.finish();
        assertGrayFree(x.screen(ResultScreen.class));
    }

    private static NamedTextColor colourOf(Component line) {
        var colour = line.color();
        return (NamedTextColor) (colour != null ? colour : line.children().getFirst().color());
    }

    /**
     * Gray stays on the buttons that are off; the text of a body is white, green, red or yellow.
     */
    private static void assertGrayFree(Screen screen) {
        for (var line : screen.body()) assertGrayFree(line);
    }

    private static void assertGrayFree(Component part) {
        assertTrue(part.color() != NamedTextColor.GRAY && part.color() != NamedTextColor.DARK_GRAY, "gray in " + UiFixture.plain(part));
        part.children().forEach(UiResultTextTest::assertGrayFree);
    }
}
