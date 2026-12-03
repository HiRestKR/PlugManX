package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DryRunAndAdminTest {
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private CoreFixture f;

    @BeforeEach
    void setUp() {
        f = CoreFixture.server(root, FakePlugin.of("Base"), FakePlugin.of("User").required("Base"), FakePlugin.of("Guard")).start();
        f.platform.protect("Guard");
    }

    @AfterEach
    void clean() {
        f.platform.assertClean();
    }

    private Map<String, String> files() throws IOException {
        var found = new TreeMap<String, String>();
        try (var stream = Files.walk(root)) {
            for (var file : stream.filter(Files::isRegularFile).toList())
                found.put(root.relativize(file).toString(), Files.size(file) + " " + Files.getLastModifiedTime(file));
        }
        return found;
    }

    @Test
    void dryrunShowsThePlanAndTouchesNothing() throws Exception {
        f.platform.install(FakePlugin.of("Base").version("2.0"));
        var before = files();
        f.platform.log().clear();
        var stored = f.core.store().running(Base());
        assertEquals("""
            미리 보기: 다시 불러오기 Base
            내릴 순서: User, Base
            올릴 순서: Base, User
            파일: Base 1.0 -> 2.0
            파일: User 1.0 -> 1.0
            """.strip(), f.ask("dryrun base").lines().limit(5).reduce((a, b) -> a + "\n" + b).orElseThrow());
        assertTrue(f.ask("dryrun Base").endsWith("실행할 수 있습니다. 바뀐 것은 없습니다."));
        for (var command : List.of("dryrun all", "dryrun unload Base", "dryrun unload Base --force", "dryrun disable all", "dryrun load X",
            "dryrun restart User --data", "dryrun enable all", "dryrun Guard", "dryrun nobody")) assertFalse(f.ask(command).isEmpty(), command);
        assertEquals(List.of(), f.platform.log().lines().stream()
            .filter(line -> !List.of("descriptor", "inspect", "users").contains(line.split(" ")[0])).toList());
        assertEquals(before, files());
        assertEquals(stored, f.core.store().running(Base()));
        assertEquals(List.of(), f.results);
    }

    private static FakePlugin flags(String name) {
        return FakePlugin.of(name).required("Base").finding(kr.hirest.plugman.core.model.Feature.WORLDGUARD_FLAGS, kr.hirest.plugman.core.model.Support.FORCE_ONLY, "x");
    }

    @Test
    void dryrunSaysThatWorldGuardComesAlong() {
        f.platform.running(FakePlugin.of("WorldGuard"), flags("Flags"));
        var text = f.ask("dryrun Base");
        assertTrue(text.startsWith("미리 보기: 다시 불러오기 Base"), text);
        assertTrue(text.contains("Flags 때문에 WorldGuard도 함께 다시 불러옵니다"), text);
        assertTrue(text.lines().anyMatch(line -> line.startsWith("올릴 순서:") && line.contains("WorldGuard")), text);
        assertTrue(text.endsWith("실행할 수 있습니다. 바뀐 것은 없습니다."), text);
        for (var i = 0; i < 4; i++) f.platform.running(flags("F" + i));
        assertTrue(f.ask("dryrun Base").contains("Flags, F0, F1 외 2개 때문에 WorldGuard도 함께 다시 불러옵니다"), f.ask("dryrun Base"));
    }

    private static kr.hirest.plugman.core.model.PluginId Base() {
        return new kr.hirest.plugman.core.model.PluginId("Base");
    }

    @Test
    void dryrunSaysWhyNot() {
        assertTrue(f.ask("dryrun unload Base").endsWith("실행 불가: 사용 중인 플러그인이 있습니다: User. 함께 내리려면 --force"));
        assertTrue(f.ask("dryrun Guard").contains("실행 불가: 보호된 플러그인입니다: Guard"));
        assertTrue(f.ask("dryrun all").contains("건너뜀: Guard (보호됨)"));
        assertTrue(f.ask("dryrun enable all").endsWith("할 일이 없습니다."));
        assertTrue(f.ask("dryrun load Missing").startsWith("미리 보기: 불러오기 Missing"));
        assertTrue(f.ask("dryrun load ../x").contains("폴더 없이"));
        for (var i = 0; i < 10; i++) f.platform.running(FakePlugin.of("X" + i));
        assertTrue(f.ask("dryrun all").contains("플러그인 12개를 함께 처리하므로 confirm이 필요합니다."));
        assertTrue(f.ask(TestActor.with("plugman.dryrun"), "dryrun all").contains("미리 보기"), "needs no permission of its own");
    }

    @Test
    void checkShowsFailuresAndExcluded() throws Exception {
        Files.writeString(root.resolve("plugins/PlugManX/config.yml"), "version: 100\nupdateCheck:\n  exclude: [Guard]\n");
        f.ask("reloadconfig");
        var answer = f.ask("check all");
        assertTrue(answer.startsWith("[PlugMan] 업데이트를 확인합니다...\nBase: 확인 실패 ("), answer);
        assertTrue(answer.contains("\nGuard: 확인 제외\n"), answer);
        assertTrue(answer.endsWith("[PlugMan] 확인 끝. 새 버전 0, 최신 0, 모름 2"), answer);
        assertFalse(f.ask("check Guard").contains("확인 끝"));
        assertTrue(f.ask("check nobody").contains("찾을 수 없습니다: nobody"));
        var actor = TestActor.with("plugman.check");
        assertEquals("[PlugMan] 권한이 없습니다.", f.ask(actor, "check *"));
    }

    @Test
    void checkWritesAFile() throws Exception {
        var answer = f.ask("check all -f");
        assertEquals("""
            [PlugMan] 업데이트를 확인합니다...
            [PlugMan] 확인 끝. 새 버전 0, 최신 0, 모름 3
            [PlugMan] 저장했습니다: plugins/PlugManX/updates.txt""", answer);
        var lines = Files.readAllLines(root.resolve("plugins/PlugManX/updates.txt"));
        assertEquals(4, lines.size());
        assertTrue(lines.getFirst().startsWith("Base: 확인 실패"));
        Files.delete(root.resolve("plugins/PlugManX/updates.txt"));
        Files.createDirectories(root.resolve("plugins/PlugManX/updates.txt/x"));
        assertTrue(f.ask("check Base -f").contains("결과를 저장하지 못했습니다: "));
    }

    @Test
    void oneCheckAtATime() {
        var first = TestActor.admin();
        var second = TestActor.admin();
        f.run(first, "check all");
        f.run(second, "check Base");
        f.tasks.runUntilIdle();
        assertEquals("[PlugMan] 이미 확인하는 중입니다.", second.text());
        assertTrue(first.text().contains("확인 끝"));
        assertFalse(f.ask("check Base").contains("이미"));
    }

    @Test
    void dumpWritesTheList() throws Exception {
        assertEquals("[PlugMan] 목록을 저장했습니다: plugins/PlugManX/versions.txt", f.ask("dump"));
        assertEquals(3, Files.readAllLines(root.resolve("plugins/PlugManX/versions.txt")).size());
        Files.delete(root.resolve("plugins/PlugManX/versions.txt"));
        Files.createDirectories(root.resolve("plugins/PlugManX/versions.txt/x"));
        assertEquals("[PlugMan] 저장하지 못했습니다.", f.ask("dump"));
    }

    @Test
    void reloadModeShowsAndKeeps() throws Exception {
        assertEquals("[PlugMan] 함께 다시 불러오기 방식: LINKED (실제로 쓰는 플러그인)", f.ask("reloadmode"));
        assertTrue(f.ask("reloadmode most").startsWith("[PlugMan] 없는 방식입니다: most."));
        assertEquals("[PlugMan] 방식을 바꿨습니다: REQUIRED_ONLY (꼭 필요한 플러그인만)", f.ask("reloadmode required_only"));
        assertEquals(DependentsMode.REQUIRED_ONLY, f.core.config().values().dependentsMode());
        assertTrue(Files.readString(root.resolve("plugins/PlugManX/config.yml")).contains("reloadDependentsMode: REQUIRED_ONLY"));
        f.ask("reloadmode OFF");
        assertFalse(f.ask("reload Base").contains("함께 처리"));
        Files.delete(root.resolve("plugins/PlugManX/config.yml"));
        assertEquals("[PlugMan] 설정을 저장하지 못했습니다.", f.ask("reloadmode ALL"));
    }

    @Test
    void brokenMessagesKeepTheOldOnes() throws Exception {
        var file = root.resolve("plugins/PlugManX/messages.yml");
        Files.writeString(file, "messages-version: 100\nerror: [");
        assertTrue(f.ask("reloadconfig").startsWith("[PlugMan] 메시지 파일을 읽지 못했습니다."));
        Files.writeString(file, "messages-version: 100\nlist:\n  enabled: '<{0}>'\n");
        f.ask("reloadconfig");
        assertTrue(f.ask("list").contains("<Base>"));
    }

    @Test
    void guiOpensForPlayersOnly() {
        assertEquals("", f.ask("gui"));
        assertEquals(1, f.opened.size());
        assertEquals("[PlugMan] 게임 안에서만 쓸 수 있습니다.", f.ask(TestActor.console(), "gui"));
        f.guiWorks = false;
        assertEquals("[PlugMan] 화면을 열지 못했습니다. 콘솔을 확인하세요.", f.ask("gui"));
    }
}
