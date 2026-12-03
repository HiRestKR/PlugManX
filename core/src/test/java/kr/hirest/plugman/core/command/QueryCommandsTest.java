package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryCommandsTest {
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private CoreFixture f;

    @BeforeEach
    void setUp() {
        f = CoreFixture.server(root, FakePlugin.of("Base").authors("Ann", "Bob").commands("base", "b:base").provides("OldBase"),
            FakePlugin.of("User").required("Base").kind(PluginKind.BUKKIT), FakePlugin.of("Soft").optional("OldBase"),
            FakePlugin.of("My Plugin").version("2.0"), FakePlugin.of("Hidden"));
        f.platform.disabled(FakePlugin.of("Dead"));
        f.platform.protect("Hidden");
        f.platform.linkage().link("Hidden", "Base", "x.Y", true);
        f.start();
        f.console.clear();
    }

    @AfterEach
    void clean() {
        f.platform.assertClean();
        assertEquals(java.util.List.of(), f.console);
    }

    @Test
    void listGroupsByKindAndSortsByName() {
        assertEquals("""
            [PlugMan] Paper 플러그인 (5): Base, Dead, Hidden, My Plugin, Soft
            [PlugMan] Bukkit 플러그인 (1): User""", f.ask("list"));
        assertTrue(f.ask("list -v").contains("Base (1.0), Dead (1.0), Hidden (1.0), My Plugin (2.0)"));
    }

    @Test
    void emptyListAndVelocity(@TempDir Path other) {
        var v = CoreFixture.velocity(other).start();
        assertEquals("[PlugMan] 없음", v.ask("list"));
        v.platform.running(FakePlugin.of("Proxy").kind(PluginKind.VELOCITY));
        assertEquals("[PlugMan] Velocity 플러그인 (1): Proxy", v.ask("list"));
    }

    @Test
    void infoShowsOnlyWhatIsThere() {
        assertEquals("""
            플러그인 정보: Base
            상태: 켜짐
            버전: 1.0
            종류: Paper
            제작자: Ann, Bob
            사용 중: User, Soft
            파일: plugins/Base.jar""", f.ask("info base"));
        assertTrue(f.ask("info Hidden").contains("상태: 켜짐, 보호됨"));
        assertTrue(f.ask("info dead").contains("상태: 꺼짐"));
        assertTrue(f.ask("info my plugin").startsWith("플러그인 정보: My Plugin"));
        assertTrue(f.ask("info oldbase").startsWith("플러그인 정보: Base"));
        assertTrue(f.ask("info User").contains("필요: Base"));
        assertTrue(f.ask("info Soft").contains("선택: OldBase"));
    }

    @Test
    void unknownPluginNamesTheClosestOnes() {
        assertEquals("[PlugMan] 플러그인을 찾을 수 없습니다: Bsae\n[PlugMan] 비슷한 이름: Base".replace("Bsae", "Bas"), f.ask("info Bas"));
        assertEquals("[PlugMan] 플러그인을 찾을 수 없습니다: Nothing", f.ask("usage Nothing"));
        assertEquals("[PlugMan] 플러그인을 찾을 수 없습니다: plugin\n[PlugMan] 비슷한 이름: My Plugin", f.ask("deps plugin"));
    }

    @Test
    void depsShowsDeclaredAndRealUsers() {
        assertEquals("""
            의존 관계: Base
            이 플러그인이 필요한 플러그인: User, Soft
            실제로 클래스를 쓰는 플러그인: Hidden""", f.ask("deps Base"));
        assertEquals("의존 관계: My Plugin\n없음", f.ask("deps My Plugin"));
        assertEquals("의존 관계: Dead\n없음", f.ask("deps Dead"));
    }

    @Test
    void usageAndLookup() {
        assertEquals("[PlugMan] 명령어: base", f.ask("usage Base"));
        assertEquals("[PlugMan] 등록된 명령어가 없습니다.", f.ask("usage User"));
        assertEquals("[PlugMan] /base: Base", f.ask("lookup base"));
        assertEquals("[PlugMan] /BASE: Base", f.ask("lookup /BASE"));
        assertEquals("[PlugMan] 등록되지 않은 명령어입니다: /none", f.ask("lookup none"));
        assertEquals("[PlugMan] 명령어를 적으세요.\n[PlugMan] 사용법: /plugman lookup <명령어> 명령어의 주인", f.ask("lookup"));
    }

    @Test
    void helpShowsPermittedLinesOnly(@TempDir Path other) {
        var some = f.ask(TestActor.with("plugman.help", "plugman.list"), "");
        assertEquals("------ [ PlugMan ] ------\n/plugman help 도움말\n/plugman list [-v] 목록", some);
        var all = f.ask("help");
        assertTrue(all.contains("/plugman gui ") && all.contains("--data"));
        var v = CoreFixture.velocity(other).start().ask(TestActor.console(), "help");
        assertFalse(v.contains("gui") || v.contains("--data"));
        assertTrue(v.contains("/plugmanvelocity reload") && v.contains("--force"));
    }

    @Test
    void reportWithoutReports() {
        assertEquals("[PlugMan] 기록이 없습니다.", f.ask("report"));
        assertEquals("[PlugMan] 기록이 없습니다.", f.ask("report last 20"));
        assertEquals("[PlugMan] 기록이 없습니다.", f.ask("report Base"));
        assertEquals("[PlugMan] 보고서를 찾을 수 없습니다: 20260101-000000-000", f.ask("report 20260101-000000-000"));
        assertTrue(f.ask("report last 21").startsWith("[PlugMan] 사용법: "));
        assertTrue(f.ask("report last x").startsWith("[PlugMan] 사용법: "));
        assertEquals("내린 플러그인의 메모리 상태\n지켜보는 플러그인이 없습니다.", f.ask("report leaks"));
    }

    @Test
    void everyQueryRunsFromTheMainThreadToo() throws Exception {
        for (var command : new String[]{"help", "list", "info Base", "deps Base", "usage Base", "lookup base", "report", "report leaks"}) {
            var actor = TestActor.admin();
            f.tasks.callMain(() -> {
                f.run(actor, command);
                return null;
            });
            f.tasks.runUntilIdle();
            assertEquals(f.ask(command), actor.text(), command);
            assertFalse(actor.lines().isEmpty(), command);
        }
    }
}
