package kr.hirest.plugman.core.ui;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.testkit.FakePlugin;
import net.kyori.adventure.text.format.NamedTextColor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * List and detail: every button, every state.
 */
class UiScreensTest {
    @TempDir
    Path root;
    private UiFixture x;

    @AfterEach
    void end() {
        if (x != null) x.offMainAllowed = true;
        CoreFixture.closeAll();
        if (x != null) x.f.core.close();
    }

    private static UiInputs search(String text) {
        return new UiInputs(text, false, false);
    }

    @Test
    void theListShowsStatesColoursAndTips() throws Exception {
        var server = CoreFixture.server(root, FakePlugin.of("beta").version("2").authors("Ann"), FakePlugin.of("Alpha").required("beta"), FakePlugin.of("Guard"));
        server.platform.protect("Guard").disabled(FakePlugin.of("Dead"));
        x = UiFixture.start(server);
        x.open();
        var list = x.screen(ListScreen.class);
        assertEquals("플러그인 관리", x.title());
        assertEquals(List.of("검색", "새로 고침", "Alpha", "beta", "Dead (꺼짐)", "Guard (보호)", "닫기"), UiFixture.labels(list));
        assertEquals("전체 4, 켜짐 3, 꺼짐 1, 1/1쪽", x.body());
        assertEquals(List.of(NamedTextColor.GREEN, NamedTextColor.GREEN, NamedTextColor.RED, NamedTextColor.GRAY),
            list.grid().subList(2, 6).stream().map(button -> button.label().color()).toList());
        assertEquals("beta 2, 켜짐, 사용 중 1", UiFixture.plain(list.grid().get(3).tooltip().orElseThrow()));
        assertEquals(new UiAction.Detail("beta"), list.grid().get(3).action());
        assertEquals("q", list.search().key());
        assertEquals(32, list.search().maxLength());
        assertEquals("", list.search().initial());
    }

    @Test
    void noPluginAndNoMatch() throws Exception {
        x = UiFixture.start(root);
        x.open();
        assertTrue(x.body().endsWith("표시할 플러그인이 없습니다."), x.body());
        assertEquals(List.of("검색", "새로 고침", "닫기"), UiFixture.labels(x.screen()));
        x.press("검색", search("zzz"));
        assertTrue(x.body().contains("표시할 플러그인이 없습니다."), x.body());
        x.f.platform.running(FakePlugin.of("A"));
        x.press("새로 고침");
        assertTrue(x.body().endsWith("검색 결과가 없습니다: zzz"), x.body());
        assertEquals("zzz", x.screen(ListScreen.class).search().initial());
        x.press("검색", search(""));
        assertTrue(UiFixture.labels(x.screen()).contains("A"));
    }

    @Test
    void searchIgnoresCaseLooksAtAuthorsAndIsCut() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("Alpha").authors("Zed"), FakePlugin.of("Beta"));
        x.open();
        x.press("검색", search("  ALPH "));
        assertEquals(List.of("검색", "새로 고침", "Alpha", "닫기"), UiFixture.labels(x.screen()));
        x.press("검색", search("zED"));
        assertTrue(UiFixture.labels(x.screen()).contains("Alpha"));
        x.press("검색", search("x\n§c&c<red>" + "가".repeat(500)));
        var initial = x.screen(ListScreen.class).search().initial();
        assertEquals(32, initial.length());
        assertTrue(initial.startsWith("x &c&c<red>가"), initial);
        x.press("검색", search("a".repeat(31) + "😀"));
        assertEquals("a".repeat(31), x.screen(ListScreen.class).search().initial(), "no half surrogate");
    }

    @Test
    void pagesOfSixteen_keptOnBack() throws Exception {
        x = UiFixture.start(root, UiFixture.many(33));
        x.open();
        assertEquals(4 + 16 + 1, x.screen().buttons().size());
        assertTrue(x.body().endsWith("1/3쪽"));
        assertEquals(NamedTextColor.GRAY, x.screen(ListScreen.class).grid().get(2).label().color());
        x.press("이전");
        assertTrue(x.body().endsWith("1/3쪽"), "gray, shown again");
        x.press("다음");
        x.press("다음");
        assertEquals(List.of("검색", "새로 고침", "이전", "다음", "P32", "닫기"), UiFixture.labels(x.screen()));
        assertEquals(NamedTextColor.GRAY, x.screen(ListScreen.class).grid().get(3).label().color());
        x.press("다음");
        assertTrue(x.body().endsWith("3/3쪽"));
        x.press("P32");
        x.press("뒤로");
        assertTrue(x.body().endsWith("3/3쪽"));
        x.press("새로 고침");
        assertTrue(x.body().endsWith("3/3쪽"));
        x.press("검색", search("p0"));
        assertTrue(x.body().endsWith("1/1쪽"), x.body());
        x.press("P03");
        x.press("뒤로");
        assertEquals("p0", x.screen(ListScreen.class).search().initial());
    }

    @Test
    void fewerPagesThanBefore() throws Exception {
        x = UiFixture.start(root, UiFixture.many(17));
        x.open();
        x.press("다음");
        x.f.ask("unload P16");
        x.press("새로 고침");
        assertTrue(x.body().endsWith("1/1쪽"), x.body());
    }

    @Test
    void longAndColouredNamesStayPlain() throws Exception {
        var name = "N".repeat(300);
        x = UiFixture.start(root, FakePlugin.of("A").version("§c&c<red>1\n2" + "v".repeat(300)).authors("&cBad", "x".repeat(300)));
        x.open();
        var tip = UiFixture.plain(x.screen(ListScreen.class).grid().get(2).tooltip().orElseThrow());
        assertTrue(tip.startsWith("A &c&c<red>1 2vv") && tip.length() < 230, tip);
        x.press("A");
        for (var line : UiFixture.lines(x.screen())) assertTrue(line.length() <= 210 && !line.contains("\n") && !line.contains("§"), line);
        assertTrue(x.body().contains("제작자: &cBad, xxx"), x.body());
        assertEquals(20, UiText.label(name).length());
        assertEquals(200, UiText.cut(name).length());
    }

    @Test
    void detailOfAPluginThatRunsFromTheJarStoreNamesTheStoredFile() throws Exception {
        var server = CoreFixture.server(root);
        var sha = "12ab34cd" + "0123456789abcdef".repeat(3) + "01234567";
        server.platform.runningFrom(FakePlugin.of("Back"), root.resolve("plugins/PlugManX/jars").resolve(sha + ".jar"));
        x = UiFixture.start(server);
        x.open();
        x.press("Back");
        assertEquals("파일: 되돌린 이전 파일 (12ab34cd….jar)", UiFixture.lines(x.screen(DetailScreen.class)).getLast());
    }

    @Test
    void detailOfARunningPlugin() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("Lib"), FakePlugin.of("A").version("7").required("Lib").authors("Ann", "Bob"), FakePlugin.of("User").optional("A"));
        x.open();
        x.press("A");
        var detail = x.screen(DetailScreen.class);
        assertEquals("A", x.title());
        assertEquals(List.of("다시 불러오기", "내리기", "끄기", "마지막 결과", "뒤로"), UiFixture.labels(detail));
        assertEquals(List.of("data", "force"), detail.toggles().stream().map(UiToggle::key).toList());
        assertEquals(List.of("상태: 켜짐", "버전: 7", "종류: Paper", "제작자: Ann, Bob", "필요: Lib", "사용 중: User", "파일: plugins/A.jar"), UiFixture.lines(detail));
        x.press("마지막 결과");
        assertEquals("아직 결과가 없습니다.", UiFixture.lines(x.screen(DetailScreen.class)).getFirst());
        x.f.ask("reload A");
        x.press("뒤로");
        x.press("A");
        assertEquals("마지막 결과: 다시 불러오기, 성공", UiFixture.lines(x.screen()).getLast());
        x.press("마지막 결과");
        assertEquals("다시 불러왔습니다: A 7", UiFixture.lines(x.screen(ResultScreen.class)).getFirst());
        x.press("목록으로");
        assertInstanceOf(ListScreen.class, x.screen());
    }

    @Test
    void detailOfADisabledAndOfAProtectedPlugin() throws Exception {
        var server = CoreFixture.server(root, FakePlugin.of("Guard"));
        server.platform.protect("Guard").disabled(FakePlugin.of("Dead"));
        x = UiFixture.start(server);
        x.open();
        x.press("Dead (꺼짐)");
        assertEquals(List.of("내리기", "켜기", "마지막 결과", "뒤로"), UiFixture.labels(x.screen()));
        assertEquals(List.of("force"), x.screen(DetailScreen.class).toggles().stream().map(UiToggle::key).toList());
        x.press("뒤로");
        x.press("Guard (보호)");
        assertEquals("보호된 플러그인이라 조작할 수 없습니다.", UiFixture.lines(x.screen()).getFirst());
        assertEquals(List.of("마지막 결과", "새로 고침", "뒤로"), UiFixture.labels(x.screen()));
        assertEquals(List.of(), x.screen(DetailScreen.class).toggles());
        x.press("새로 고침");
        assertInstanceOf(DetailScreen.class, x.screen());
    }

    @Test
    void buttonsWithoutPermissionAreNotBuilt() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"));
        x.join(UiFixture.ONE, "plugman.gui", "plugman.disable");
        x.open();
        x.press("A");
        assertEquals(List.of("끄기", "뒤로"), UiFixture.labels(x.screen()));
        assertEquals(List.of("force"), x.screen(DetailScreen.class).toggles().stream().map(UiToggle::key).toList());
        x.join(UiFixture.ONE, "plugman.gui");
        x.press("뒤로");
        x.press("A");
        assertEquals(List.of("새로 고침", "뒤로"), UiFixture.labels(x.screen()), "never empty");
        assertEquals(List.of(), x.screen(DetailScreen.class).toggles());
    }

    @Test
    void thePluginListChangesWhileTheScreenIsOpen() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"), FakePlugin.of("B"));
        x.open();
        x.f.ask("unload A");
        x.press("A");
        assertTrue(x.body().contains("플러그인이 없어졌습니다: A"), x.body());
        x.press("B");
        x.f.ask("disable B");
        x.press("끄기");
        assertTrue(x.body().startsWith("화면이 오래되어 새로 열었습니다."), x.body());
        assertTrue(UiFixture.labels(x.screen(DetailScreen.class)).contains("켜기"));
        assertEquals(PluginState.DISABLED, x.f.platform.state("B"));
        for (var button : List.of("켜기", "마지막 결과")) {
            x.f.platform.running(FakePlugin.of("C" + button.length()));
            x.open();
            x.press("C" + button.length());
            x.f.ask("unload C" + button.length());
            x.press(button.equals("켜기") ? "다시 불러오기" : button);
            assertTrue(x.body().contains("플러그인이 없어졌습니다: C" + button.length()), x.body());
        }
        x.open();
        x.press("새로 고침");
        assertFalse(UiFixture.labels(x.screen()).contains("A"));
    }

    @Test
    void withoutViewersThereAreNoScreens() {
        var server = CoreFixture.server(root, FakePlugin.of("A")).start();
        assertTrue(server.core.ui().isEmpty());
    }

    @Test
    void theCommandOpensTheList() throws Exception {
        x = UiFixture.start(root, FakePlugin.of("A"));
        var actor = kr.hirest.plugman.core.command.TestActor.admin();
        x.join(actor.player().orElseThrow(), "plugman.gui");
        assertEquals("", x.f.ask(actor, "gui"));
        assertInstanceOf(ListScreen.class, x.screen(actor.player().get()));
        assertEquals("[PlugMan] 게임 안에서만 쓸 수 있습니다.", x.f.ask(kr.hirest.plugman.core.command.TestActor.console(), "gui"));
    }
}
