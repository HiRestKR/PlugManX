package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OperationCommandsTest {
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }

    private CoreFixture f;

    @AfterEach
    void clean() {
        f.platform.assertClean();
    }

    private CoreFixture start(FakePlugin... plugins) {
        f = CoreFixture.server(root, plugins).start();
        f.console.clear();
        return f;
    }

    private static FakePlugin[] many(int count) {
        return IntStream.range(0, count).mapToObj(i -> FakePlugin.of("P" + i)).toArray(FakePlugin[]::new);
    }

    @Test
    void everyOperationRunsToItsEnd() {
        start(FakePlugin.of("A"));
        f.platform.install(FakePlugin.of("New").version("3"));
        var answer = f.ask("load New");
        assertTrue(answer.startsWith("[PlugMan] 작업 중: 불러오기 New\n[PlugMan] 불러왔습니다: New 3\n[PlugMan] PlugManX "), answer);
        assertTrue(answer.endsWith("-load-New.txt"), answer);
        assertTrue(answer.contains("[PlugMan] 보고서: plugins/PlugManX/reports/"), answer);
        f.platform.install(FakePlugin.of("A").version("2"));
        assertTrue(f.ask("reload a").contains("[PlugMan] 다시 불러왔습니다: A 2"));
        assertTrue(f.ask("restart A").contains("[PlugMan] 다시 시작했습니다: A 2"));
        assertTrue(f.ask("disable A").contains("[PlugMan] 껐습니다: A"));
        assertEquals(PluginState.DISABLED, f.platform.state("A"));
        assertTrue(f.ask("enable A").contains("[PlugMan] 켰습니다: A"));
        assertTrue(f.ask("unload A").contains("[PlugMan] 내렸습니다: A"));
        assertEquals(PluginState.NOT_LOADED, f.platform.state("A"));
        assertEquals(6, f.results.size());
    }

    @Test
    void startAndResultGoToTheConsoleToo_once() {
        start(FakePlugin.of("A"));
        var answer = f.ask(TestActor.with("plugman.disable"), "disable A");
        assertEquals(answer, String.join("\n", f.console));
        f.console.clear();
        assertTrue(f.ask(TestActor.console(), "enable A").contains("켰습니다"));
        assertEquals(List.of(), f.console);
    }

    @Test
    void namesWithSpacesAndFlagsAnywhere() {
        start(FakePlugin.of("My Own Plugin"));
        assertTrue(f.ask("reload my --force own plugin confirm").contains("다시 불러왔습니다: My Own Plugin"));
        assertTrue(f.ask("reload My Own Plugin confirm --force").contains("다시 불러왔습니다: My Own Plugin"));
    }

    @Test
    void refusedPlans() {
        start(FakePlugin.of("Base"), FakePlugin.of("User").required("Base"), FakePlugin.of("Guard"));
        f.platform.protect("Guard").disabled(FakePlugin.of("Dead"));
        assertEquals("[PlugMan] 사용 중인 플러그인이 있습니다: User. 함께 내리려면 --force", f.ask("unload Base"));
        assertEquals("[PlugMan] 보호된 플러그인입니다: Guard", f.ask("reload Guard"));
        assertEquals("[PlugMan] 이미 켜져 있습니다: User", f.ask("enable User"));
        assertEquals("[PlugMan] 이미 꺼져 있습니다: Dead", f.ask("disable Dead"));
        assertEquals("[PlugMan] 이미 불러온 플러그인입니다: User", f.ask("load User"));
        assertEquals("[PlugMan] plugins 폴더에서 찾을 수 없습니다: Nope", f.ask("load Nope"));
        assertEquals("[PlugMan] 플러그인을 찾을 수 없습니다: Usr\n[PlugMan] 비슷한 이름: User", f.ask("reload Usr"));
        for (var bad : List.of("../x", "a/b.jar", "a\\b.jar", "..")) assertTrue(f.ask("load " + bad).startsWith("[PlugMan] 폴더 없이"), bad);
        assertEquals(List.of(), f.console);
        assertEquals(List.of("unload plugin=Base", "reload plugin=Guard", "enable plugin=User", "disable plugin=Dead", "load plugin=User",
            "load plugin=Nope", "reload plugin=Usr", "load plugin=../x", "load plugin=a/b.jar", "load plugin=a\\b.jar", "load plugin=..")
            .stream().map(text -> "PLUGMAN-RESULT op=" + text + " ok=false rolledBack=false ms=0").toList(), f.results);
        assertEquals(List.of(), f.core.reports().last(20));
        var forced = f.ask("unload Base --force");
        assertTrue(forced.contains("내렸습니다: Base") && forced.contains("함께 처리: User"), forced);
    }

    @Test
    void confirmAndDryrunPrintNoResultLine() {
        start(many(11));
        f.ask("reload all");
        f.ask("dryrun nobody");
        f.ask("dryrun load ../x");
        f.ask("dryrun P1");
        f.ask("info nobody");
        assertEquals(List.of(), f.results);
    }

    @Test
    void aRefusalComesInItsTurn() {
        start(FakePlugin.of("A"), FakePlugin.of("My Own"));
        f.platform.engine().holdPrepare("A");
        f.run(TestActor.admin(), "reload A");
        f.tasks.runUntilIdle();
        assertEquals("[PlugMan] 앞선 작업 1개가 끝나면 시작합니다: 다시 불러오기 my other", f.ask("reload my other"));
        assertEquals(List.of(), f.results);
        f.platform.engine().releasePrepare("A");
        f.tasks.runUntilIdle();
        assertEquals("PLUGMAN-RESULT op=reload plugin=my other ok=false rolledBack=false ms=0", f.results.getLast());
        assertEquals(2, f.results.size());
    }

    @Test
    void velocityHasNoData() {
        f = CoreFixture.velocity(root, many(11)).start();
        assertEquals("[PlugMan] 프록시에서는 --data를 쓸 수 없습니다.", f.ask("reload P1 --data"));
        assertTrue(f.ask("reload all").endsWith("계속하려면 /plugmanvelocity reload all confirm"));
        assertTrue(f.ask("reload").endsWith("사용법: /plugmanvelocity reload <플러그인|all> 다시 불러오기"));
        assertEquals("[PlugMan] 게임 안에서만 쓸 수 있습니다.", f.ask("gui"));
    }

    @Test
    void allOverTenNeedsConfirm() {
        start(many(11));
        assertEquals("[PlugMan] 플러그인 11개를 함께 처리합니다. 계속하려면 /plugman reload * --force confirm", f.ask("reload * --force"));
        assertEquals(List.of(), f.results);
        var answer = f.ask("reload * --force confirm");
        assertTrue(answer.contains("모두 다시 불러왔습니다.\n[PlugMan] 성공 11, 실패 0, 건너뜀 0, "), answer);
        assertEquals(1, f.results.size());
        assertEquals(1, f.core.reports().last(20).size());
        assertTrue(f.ask("disable all").contains("모두 껐습니다."));
    }

    @Test
    void aBigSingleBundleNeedsConfirm() {
        var plugins = new ArrayList<FakePlugin>();
        plugins.add(FakePlugin.of("Base"));
        for (var i = 0; i < 10; i++) plugins.add(FakePlugin.of("U" + i).required("Base"));
        start(plugins.toArray(FakePlugin[]::new));
        assertEquals("[PlugMan] 플러그인 11개를 함께 처리합니다. 계속하려면 /plugman reload Base confirm", f.ask("reload Base"));
        assertTrue(f.ask("reload Base confirm").contains("함께 처리: "));
        assertTrue(f.ask("reload U1 confirm").contains("다시 불러왔습니다: U1"), "a confirm that is not needed is accepted");
    }

    @Test
    void confirmAlwaysPlansAgain() {
        start(many(11));
        f.ask("reload all");
        f.platform.running(FakePlugin.of("Late"));
        assertTrue(f.ask("reload all confirm").contains("성공 12"));
    }

    @Test
    void allSkipsAreCountedOnce() {
        start(FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("Guard"));
        f.platform.protect("Guard");
        var answer = f.ask("reload all");
        assertTrue(answer.contains("성공 2, 실패 0, 건너뜀 1, "), answer);
        assertEquals(1, f.console.stream().filter(line -> line.contains("건너뜀: Guard (보호됨)")).count());
        assertEquals("[PlugMan] 할 일이 없습니다.", f.ask("enable all"));
    }

    @Test
    void allNamesWhatFailed() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.install(FakePlugin.of("A").version("2"));
        f.platform.engine().failOn(Step.ENABLE, "A").version("2");
        var answer = f.ask("restart all");
        assertTrue(answer.contains("실패한 플러그인: A\n[PlugMan] 성공 1, 실패 1, 건너뜀 0, "), answer);
        assertTrue(answer.contains("켜기 단계에서 실패: A - ") && answer.contains("되돌린 플러그인: A"), answer);
    }

    @Test
    void rolledBackAndDown() {
        start(FakePlugin.of("A"));
        f.platform.install(FakePlugin.of("A").version("2"));
        f.platform.engine().failOn(Step.ENABLE, "A").version("2");
        var back = f.ask("reload A");
        assertTrue(back.contains("A: 새 파일이 실패해 이전 파일로 되돌렸습니다.") && back.contains("되돌린 플러그인: A"), back);
        f.platform.engine().failOn(Step.ENABLE, "A").always();
        var down = f.ask("reload A");
        assertTrue(down.contains("A: 되돌리기도 실패했습니다. 내려간 플러그인: A"), down);
        assertFalse(down.contains("[PlugMan] 내려간 플러그인"), "named once: " + down);
        f.platform.install(FakePlugin.of("N"));
        f.platform.engine().failOn(Step.LOAD, "N");
        assertTrue(f.ask("load N").contains("[PlugMan] 불러오지 못했습니다: N\n[PlugMan] 불러오기 단계에서 실패: N - "));
    }

    @Test
    void aFailedUnloadIsNoRollbackOfAFile() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.engine().failOn(Step.CLEAN, "A").left(Left.DISABLED_LISTED);
        var answer = f.ask("reload A");
        assertTrue(answer.contains("다시 불러오지 못했습니다: A") && answer.contains("되돌린 플러그인: A"), answer);
        f.platform.engine().failOn(Step.CLEAN, "B").left(Left.DISABLED_LISTED).always();
        var stuck = f.ask("reload B");
        assertTrue(stuck.contains("내리지 못한 플러그인: B. 서버를 다시 시작하세요."), stuck);
    }

    @Test
    void aFailedDataReloadKeepsTheGoodResult() {
        start(FakePlugin.of("A"));
        f.platform.engine().failData();
        var answer = f.ask("reload A --data");
        assertTrue(answer.contains("다시 불러왔습니다: A 1.0") && answer.contains("데이터 리로드에 실패했습니다: "), answer);
        assertTrue(f.results.getFirst().contains("ok=false"));
    }

    @Test
    void gentleNoIsARefusal() {
        start(FakePlugin.of("A"));
        f.platform.hooks().refuse("A", Reason.of(MessageKey.UNLOAD_GENTLE_FAILED, "A"));
        assertEquals("[PlugMan] 작업 중: 내리기 A\n[PlugMan] 플러그인이 내리기를 거부했습니다: A", f.ask("unload A"));
        assertEquals(PluginState.ENABLED, f.platform.state("A"));
    }

    @Test
    void aSecondOperationIsQueuedWithItsPlace() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var first = TestActor.admin();
        var second = TestActor.admin();
        f.run(first, "reload A");
        f.run(second, "reload B");
        f.tasks.runUntilIdle();
        assertTrue(first.lines().getFirst().endsWith("작업 중: 다시 불러오기 A"));
        assertEquals("[PlugMan] 앞선 작업 1개가 끝나면 시작합니다: 다시 불러오기 B", second.lines().getFirst());
        assertTrue(second.text().contains("다시 불러왔습니다: B 1.0"));
    }

    @Test
    void anOperationTypedDuringTheStartWaits() {
        f = CoreFixture.server(root, FakePlugin.of("A")).startOnly();
        var actor = TestActor.admin();
        f.run(actor, "reload A");
        f.tasks.runUntilIdle();
        assertTrue(actor.text().contains("다시 불러왔습니다: A 1.0"), actor.text());
    }

    @Test
    void theActorMayLeaveAtAnyTime() {
        start(FakePlugin.of("A"));
        var actor = TestActor.with("plugman.reload");
        f.run(actor, "reload A");
        actor.leave();
        f.tasks.runUntilIdle();
        assertEquals(1, actor.refused());
        assertTrue(String.join("\n", f.console).contains("다시 불러왔습니다: A 1.0"));
        assertTrue(f.console.getLast().contains("보고서: "));
    }

    @Test
    void noActorIsKeptAfterTheOperation() throws Exception {
        start(FakePlugin.of("A"));
        var held = new Object() {
            TestActor actor = TestActor.admin();
        };
        for (var command : List.of("reload A", "unload A", "load A", "dryrun A", "reload all", "disable A", "check A", "dump"))
            f.ask(held.actor, command);
        var reference = new WeakReference<>(held.actor);
        held.actor = null;
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && reference.get() != null; ) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(reference.get());
    }

    @Test
    void aBrokenConfigBlocksOperationsUntilItIsRead() throws Exception {
        var config = root.resolve("plugins/PlugManX/config.yml");
        f = CoreFixture.server(root, FakePlugin.of("A"));
        Files.writeString(config, "version: 100\nreloadDependentsMode: [");
        f.start();
        assertTrue(f.ask("reload A").startsWith("[PlugMan] config.yml을 읽을 수 없어 작업할 수 없습니다. 2번째 줄"), f.ask("reload A"));
        f.results.clear();
        f.ask("reload A");
        f.ask("restart all");
        assertEquals(List.of("PLUGMAN-RESULT op=reload plugin=A ok=false rolledBack=false ms=0",
            "PLUGMAN-RESULT op=restart plugin=all ok=false rolledBack=false ms=0"), f.results);
        assertTrue(f.ask("dryrun A").contains("실행 불가: config.yml을 읽을 수 없어"));
        assertTrue(f.ask("reloadmode OFF").contains("config.yml을 읽을 수 없어"));
        assertTrue(f.ask("list").contains("A"));
        assertTrue(f.ask("reloadconfig").startsWith("[PlugMan] 설정을 읽지 못했습니다."));
        Files.writeString(config, "version: 100\nreloadDependentsMode: OFF\n");
        assertEquals("[PlugMan] 설정과 메시지를 다시 읽었습니다.", f.ask("reloadconfig"));
        assertEquals(DependentsMode.OFF, f.core.config().values().dependentsMode());
        assertTrue(f.ask("reload A").contains("다시 불러왔습니다"));
    }

    @Test
    void aFailedSelfCheckRefusesOperationsOnly() {
        f = CoreFixture.server(root, FakePlugin.of("A"));
        f.platform.selfCheck(new SelfCheck(false, List.of("x.y"), List.of(), "fake"));
        f.start();
        for (var command : List.of("reload A", "unload A", "disable A", "restart all", "load Z"))
            assertTrue(f.ask(command).contains("없는 내부 요소: x.y"), command);
        assertTrue(f.ask("dryrun A").contains("실행 불가: "));
        assertTrue(f.ask("info A").contains("플러그인 정보: A"));
    }

    @Test
    void aFindingThatNeedsDataIsSaid() {
        f = CoreFixture.server(root, FakePlugin.of("A").finding(Feature.TAGS, Support.NEEDS_DATA, "tags")).start();
        assertTrue(f.ask("dryrun A").contains("- A 태그: --data 필요 (tags)"));
        f.ask("reload A");
    }

    @Test
    void closeInTheMiddleTellsTheConsole() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.engine().quiet("A", false, false, false, false).mayLoadUnquiet();
        var actor = TestActor.admin();
        f.run(actor, "reload A");
        while (f.platform.state("A") == PluginState.ENABLED) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        f.tasks.callMain(() -> {
            f.core.close();
            return null;
        });
        assertTrue(f.console.getLast().contains("보고서: "), f.console.toString());
        assertTrue(f.console.stream().anyMatch(line -> line.startsWith("[PlugMan] 다시 불러왔습니다: A")), f.console.toString());
        f.tasks.runUntilIdle();
        assertEquals("[PlugMan] 서버가 종료되는 중입니다.", f.ask("reload A"));
    }

    @Test
    void closeDuringAllEndsItWithOneReport() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.engine().quiet("A", false, false, false, false).quiet("B", false, false, false, false).mayLoadUnquiet();
        f.run(TestActor.admin(), "reload all");
        while (f.platform.state("A") == PluginState.ENABLED && f.platform.state("B") == PluginState.ENABLED) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        f.tasks.callMain(() -> {
            f.core.close();
            return null;
        });
        assertEquals(1, f.core.reports().last(20).size());
        assertEquals(1, f.results.size());
        assertTrue(f.console.stream().anyMatch(line -> line.contains("성공 ")), f.console.toString());
        f.tasks.runUntilIdle();
    }
}
