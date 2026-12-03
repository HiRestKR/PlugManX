package kr.hirest.plugman.core.command;

import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * One test or more per finding of the review of this package.
 */
class ReviewFindingsTest {
    private static final PluginId A = new PluginId("A");
    private static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);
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

    private void start(FakePlugin... plugins) {
        f = CoreFixture.server(root, plugins).start();
        f.console.clear();
    }

    private static FakePlugin[] many(int count) {
        return IntStream.range(0, count).mapToObj(i -> FakePlugin.of("P" + i)).toArray(FakePlugin[]::new);
    }

    private List<String> outcomes() {
        return f.results.stream().map(line -> line.replace("PLUGMAN-RESULT ", "").replaceAll(" rolledBack.*", "")).toList();
    }

    private Plan plan(Op op, String... names) throws Exception {
        var future = f.core.planner().plan(op, List.of(names).stream().map(PluginId::new).toList(), false, PLAIN);
        f.tasks.runUntilIdle();
        return future.get(60, TimeUnit.SECONDS);
    }

    // ---- 2, 5 ----

    @Test
    void commandsOfOneTickRunInTheOrderTheyWereTyped() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.install(FakePlugin.of("New"));
        for (var command : List.of("disable A", "disable B", "enable A", "load New", "unload New", "enable all"))
            f.run(TestActor.admin(), command);
        f.tasks.runUntilIdle();
        assertEquals(List.of("op=disable plugin=A ok=true", "op=disable plugin=B ok=true", "op=enable plugin=A ok=true",
            "op=load plugin=New ok=true", "op=unload plugin=New ok=true", "op=enable plugin=all ok=true"), outcomes());
    }

    @Test
    void theQueueIsSaidAtOnceAndARefusalInItsTurn() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.engine().holdPrepare("A");
        f.run(TestActor.admin(), "reload A");
        f.tasks.runUntilIdle();
        var wrong = TestActor.admin();
        var late = TestActor.admin();
        f.run(wrong, "enable B");
        f.run(late, "disable B");
        assertEquals("[PlugMan] 앞선 작업 1개가 끝나면 시작합니다: 켜기 B", wrong.text());
        assertEquals("[PlugMan] 앞선 작업 2개가 끝나면 시작합니다: 끄기 B", late.text());
        f.tasks.runUntilIdle();
        assertEquals(1, wrong.lines().size());
        f.platform.engine().releasePrepare("A");
        f.tasks.runUntilIdle();
        assertEquals("[PlugMan] 이미 켜져 있습니다: B", wrong.lines().getLast());
        assertTrue(late.text().contains("껐습니다: B"));
        assertEquals(List.of("op=reload plugin=A ok=true", "op=enable plugin=B ok=false", "op=disable plugin=B ok=true"), outcomes());
    }

    @Test
    void theSeventeenthThatWaitsIsRefusedAtOnce() {
        start(many(20));
        f.platform.engine().holdPrepare("P0");
        for (var i = 0; i < 17; i++) f.run(TestActor.admin(), "reload P" + i);
        f.tasks.runUntilIdle();
        var actor = TestActor.admin();
        f.run(actor, "reload P17");
        assertEquals("[PlugMan] 기다리는 작업이 너무 많습니다. 최대 16개입니다.", actor.text());
        assertEquals(List.of("op=reload plugin=P17 ok=false"), outcomes());
        f.platform.engine().releasePrepare("P0");
        f.tasks.runUntilIdle();
        assertEquals(18, f.results.size());
    }

    @Test
    void aConfirmRequestGivesTheSlotBack() {
        start(many(11));
        var first = TestActor.admin();
        var second = TestActor.admin();
        f.run(first, "reload all");
        f.run(second, "reload P1");
        f.tasks.runUntilIdle();
        assertTrue(first.text().endsWith("계속하려면 /plugman reload all confirm"));
        assertTrue(second.text().contains("다시 불러왔습니다: P1"));
        assertEquals(List.of("op=reload plugin=P1 ok=true"), outcomes());
    }

    @Test
    void aCommandWaitsForAnOperationThatOthersStarted() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var direct = f.core.operations().run(plan(Op.DISABLE, "A"));
        var actor = TestActor.admin();
        f.run(actor, "disable B");
        assertTrue(actor.text().contains("앞선 작업 1개"));
        f.tasks.runUntilIdle();
        assertTrue(direct.join().success());
        assertEquals(List.of("op=disable plugin=A ok=true", "op=disable plugin=B ok=true"), outcomes());
    }

    @Test
    void whatIsAskedBeforeTheStartIsOverKeepsItsOrder() {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B")).startOnly();
        var order = new ArrayList<String>();
        for (var name : List.of("1", "2", "3"))
            f.core.launcher().plan(Op.RELOAD, List.of(A), false, PLAIN).thenAccept(plan -> order.add(name));
        for (var command : List.of("disable A", "disable B", "enable A")) f.run(TestActor.admin(), command);
        f.tasks.runUntilIdle();
        assertEquals(List.of("1", "2", "3"), order);
        assertEquals(List.of("op=disable plugin=A ok=true", "op=disable plugin=B ok=true", "op=enable plugin=A ok=true"), outcomes());
    }

    // ---- 1 ----

    @Test
    void aJarThatWasReplacedBeforeTheStartIsNotTheRunningOne() {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B"));
        f.view.loadedAt.put(A, Instant.parse("2020-01-01T00:00:00Z"));
        f.start();
        assertTrue(f.core.store().running(A).isEmpty());
        assertTrue(f.core.store().running(new PluginId("B")).isPresent());
        assertTrue(f.ask("dryrun A").contains("이전 파일이 없어 되돌릴 수 없음 (실행 후 파일이 바뀜)"), f.ask("dryrun A"));
        assertFalse(f.ask("dryrun B").contains("되돌릴 수 없음"));
        // the next load is recorded by the operation itself
        f.view.loadedAt.clear();
        f.ask("reload A");
        assertFalse(f.ask("dryrun A").contains("되돌릴 수 없음"));
    }

    @Test
    void aReplacedJarHasNoWayBackNotEvenToAnOlderCopy() throws Exception {
        start(FakePlugin.of("A"));
        assertTrue(f.core.store().running(A).isPresent());
        f.core.close();
        f.platform.install(FakePlugin.of("A").version("2"));
        f.view.loadedAt.put(A, Instant.parse("2020-01-01T00:00:00Z"));
        f.start();
        assertTrue(f.core.store().running(A).isEmpty());
        assertTrue(f.ask("dryrun A").contains("주의: A: 이전 파일이 없어 되돌릴 수 없음 (실행 후 파일이 바뀜)"), f.ask("dryrun A"));
        f.platform.engine().failOn(Step.ENABLE, "A").version("2");
        var answer = f.ask("reload A");
        assertTrue(answer.contains("A: 되돌리기도 실패했습니다. 내려간 플러그인: A"), answer);
        assertTrue(answer.contains("이전 파일이 보관되어 있지 않음: A"), answer);
        assertEquals(PluginState.NOT_LOADED, f.platform.state("A"));
    }

    @Test
    void anotherReasonIsSaidOnceInTheRisk() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"));
        Files.writeString(root.resolve("plugins/PlugManX/config.yml"), String.join(System.lineSeparator(), "version: 100", "jarStore:", "  maxFileMb: 0"));
        f.start();
        var answer = f.ask("dryrun A");
        assertTrue(answer.contains("주의: A: 이전 파일이 없어 되돌릴 수 없음 (파일이 너무 큼)"), answer);
        assertFalse(answer.contains("(A:"), answer);
    }

    @Test
    void aRestartInTheSameJvmGetsTheStore() {
        start(FakePlugin.of("A"));
        f.core.close();
        f.platform.running(FakePlugin.of("B"));
        f.start();
        assertFalse(String.join("", f.console).contains("보관 폴더에 쓸 수 없어"), f.console.toString());
        assertTrue(f.core.store().running(A).isPresent());
        assertTrue(f.core.store().running(new PluginId("B")).isPresent());
    }

    @Test
    void anUpdateThatACrashInterruptedIsSettledBeforeTheFirstOperation() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"));
        var old = FakePlugin.of("A").write(root.resolve("plugins/A-old.jar"));
        var entry = new com.google.gson.JsonObject();
        entry.addProperty("id", "A");
        entry.addProperty("from", root.resolve("plugins/update/A.jar").toString());
        entry.addProperty("to", root.resolve("plugins/A.jar").toString());
        entry.addProperty("origin", old.toString());
        var all = new com.google.gson.JsonArray();
        all.add(entry);
        var marker = Files.writeString(root.resolve("plugins/PlugManX/plugins.move"), all.toString());
        f.startOnly();
        f.core.ready().thenRun(() -> {
            if (Files.exists(old) || Files.exists(marker)) f.console.add("ready too early");
        });
        assertTrue(Files.exists(old), "nothing on the calling thread");
        f.tasks.runUntilIdle();
        assertTrue(f.core.ready().isDone());
        assertFalse(Files.exists(old) || Files.exists(marker));
        assertFalse(f.console.contains("ready too early"));
    }

    @Test
    void aStartThatIsClosedSettlesNothing() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"));
        var marker = Files.writeString(root.resolve("plugins/PlugManX/plugins.move"), "[]");
        f.startOnly();
        f.core.close();
        f.tasks.runUntilIdle();
        assertTrue(Files.exists(marker));
    }

    // ---- 3 ----

    @Test
    void aResultThatComesWhilePlugManXIsDisabledIsPrinted() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.install(FakePlugin.of("A").version("2"));
        f.platform.stopping(false).engine().holdData();
        f.run(TestActor.admin(), "reload A --data");
        while (!f.platform.order().contains("A") || f.platform.version("A").equals("1.0")) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        f.console.clear();
        f.tasks.callMain(() -> {
            f.view.disabling = true;
            f.core.close();
            return null;
        });
        var text = String.join("|", f.console);
        assertTrue(text.contains("[PlugMan] 다시 불러왔습니다: A"), text);
        assertFalse(text.contains("내부 오류"), text);
        assertTrue(f.console.getLast().contains("보고서: "), text);
        f.tasks.runUntilIdle();
        // the shutdown leaves an operation that waits for its data without finishOperation, so this server is not asked
        f = CoreFixture.server(root.resolve("other"));
    }

    // ---- 4 ----

    @Test
    void aReportThatIsStillQueuedIsWrittenByClose() throws Exception {
        start(FakePlugin.of("A"));
        f.run(TestActor.admin(), "reload all");
        while (f.results.isEmpty()) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertEquals(1, f.core.reports().last(1).size());
        f.tasks.callMain(() -> {
            f.view.disabling = true;
            f.core.close();
            return null;
        });
        try (var files = Files.walk(root.resolve("plugins/PlugManX/reports"))) {
            assertEquals(1, files.filter(file -> file.toString().endsWith(".json")).count());
        }
    }

    @Test
    void aSchedulerThatRefusesLosesNoReportLineAndKeepsNoActor() throws Exception {
        start(FakePlugin.of("A"));
        var launch = f.core.launcher().launch(plan(Op.RELOAD, "A"));
        while (f.results.isEmpty()) {
            f.tasks.runAsync();
            f.view.laterRefused = true;
            f.tasks.tick();
        }
        f.tasks.runUntilIdle();
        assertTrue(launch.report().isDone());
        f.view.laterRefused = false;
    }

    // ---- 8 ----

    @Test
    void aCheckThatBreaksSaysWhy() {
        start(FakePlugin.of("A"));
        var actor = TestActor.admin();
        f.run(actor, "check A");
        f.view.asyncRefused = true;
        f.tasks.runUntilIdle();
        f.view.asyncRefused = false;
        assertTrue(actor.text().contains("내부 오류가 났습니다. 콘솔을 확인하세요. (IllegalStateException: the plugin is disabled)"), actor.text());
        assertFalse(f.ask("check A").contains("이미 확인"));
    }

    // ---- 9 ----

    @Test
    void aDryRunRefusesTheFlagsOfItsOperation() {
        start(FakePlugin.of("A"));
        f.platform.disabled(FakePlugin.of("D"));
        for (var command : List.of("dryrun unload A --data", "dryrun disable A --data", "dryrun enable D --data"))
            assertTrue(f.ask(command).startsWith("[PlugMan] 없는 옵션입니다: --data\n[PlugMan] 사용법: "), f.ask(command));
        assertTrue(f.ask("dryrun A --data").contains("미리 보기"));
        assertTrue(f.ask("dryrun restart A --data").contains("미리 보기"));
    }

    // ---- 10 ----

    @Test
    void theSummaryDoesNotCountTheTimeInTheQueue() {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.engine().holdPrepare("A");
        f.run(TestActor.admin(), "reload A");
        f.tasks.runUntilIdle();
        var actor = TestActor.admin();
        f.run(actor, "disable all");
        f.tasks.runUntilIdle();
        f.platform.clock().advance(Duration.ofSeconds(90));
        f.platform.engine().releasePrepare("A");
        f.tasks.runUntilIdle();
        assertTrue(actor.text().matches("(?s).*성공 2, 실패 0, 건너뜀 0, [0-9]\\.[0-9]초.*"), actor.text());
    }

    // ---- 12 ----

    @Test
    void onePlanStartedTwiceKeepsTheReportOfTheFirst() throws Exception {
        start(FakePlugin.of("A"));
        var plan = plan(Op.DISABLE, "A");
        var first = f.core.launcher().launch(plan);
        var second = f.core.launcher().launch(plan);
        f.tasks.runUntilIdle();
        assertTrue(first.result().join().success());
        assertFalse(second.result().join().success());
        assertTrue(first.report().getNow(java.util.Optional.empty()).isPresent());
        assertTrue(second.report().join().isEmpty());
        var again = plan(Op.ENABLE, "A");
        f.core.launcher().launch(again);
        f.tasks.runUntilIdle();
        var reload = plan(Op.RELOAD, "A");
        var one = f.core.launcher().launch(reload);
        var two = f.core.launcher().launch(reload);
        f.tasks.runUntilIdle();
        assertTrue(one.report().getNow(java.util.Optional.empty()).isPresent());
        assertEquals(two.result().join().success(), two.report().getNow(java.util.Optional.empty()).isPresent());
    }

    // ---- 13 ----

    @Test
    void closeWaitsForACaptureThatIsWriting() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B"));
        Files.writeString(root.resolve("plugins/PlugManX/config.yml"), "version: 100\njarStore:\n  maxFileMb: 0\n");
        var writing = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        f.onConsole = line -> {
            if (!line.contains("보관하지 않음")) return;
            writing.countDown();
            try {
                go.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        f.startOnly();
        var server = new Thread(() -> f.tasks.runUntilIdle());
        server.start();
        assertTrue(writing.await(60, TimeUnit.SECONDS));
        var closing = CompletableFuture.runAsync(f.core::close);
        Thread.sleep(300);
        assertFalse(closing.isDone(), "the capture still writes");
        go.countDown();
        closing.get(60, TimeUnit.SECONDS);
        server.join(60_000);
        assertEquals(1, f.console.stream().filter(line -> line.contains("보관하지 않음")).count(), "no capture after close");
    }

    // ---- 14 ----

    @Test
    void aFileOfACheckHasATemporaryNameOfItsOwn() throws Exception {
        start(FakePlugin.of("A"));
        Files.createDirectories(root.resolve("plugins/PlugManX/updates.txt.tmp"));
        Files.createDirectories(root.resolve("plugins/PlugManX/versions.txt.tmp"));
        assertTrue(f.ask("check all -f").contains("저장했습니다"));
        assertTrue(f.ask("dump").contains("저장했습니다"));
    }

    // ---- 15 ----

    @Test
    void aNameThatEndsInConfirmIsANameFirst() {
        start(FakePlugin.of("My Confirm"), FakePlugin.of("Other"));
        f.platform.install(FakePlugin.of("New Confirm"));
        f.core.files().refresh();
        f.tasks.runUntilIdle();
        assertTrue(f.ask("reload my confirm").contains("다시 불러왔습니다: My Confirm"));
        assertTrue(f.ask("reload My Confirm confirm").contains("다시 불러왔습니다: My Confirm"));
        assertTrue(f.ask("reload Other confirm").contains("다시 불러왔습니다: Other"));
        assertTrue(f.ask("load New Confirm").contains("불러왔습니다: New Confirm"));
        assertTrue(f.ask("dryrun reload My Confirm").contains("미리 보기: 다시 불러오기 My Confirm"));
    }

    // ---- scope ----

    @Test
    void enableAndDisableAllNeedConfirmForABigBundleOnly(@TempDir Path other) {
        start(many(11));
        assertTrue(f.ask("disable all").contains("성공 11"));
        assertTrue(f.ask("enable all").contains("성공 11"));
        assertTrue(f.ask("restart all").endsWith("confirm"));
        assertTrue(f.ask("dryrun reload all").contains("confirm이 필요합니다"));
        assertFalse(f.ask("dryrun disable all").contains("confirm이 필요합니다"));
        var bundle = new ArrayList<FakePlugin>();
        bundle.add(FakePlugin.of("Base"));
        for (var i = 0; i < 10; i++) bundle.add(FakePlugin.of("U" + i).required("Base"));
        var big = CoreFixture.server(other, bundle.toArray(FakePlugin[]::new)).start();
        assertTrue(big.ask("disable all").endsWith("계속하려면 /plugman disable all confirm"));
    }

    @Test
    void allWithNothingToDoPrintsItsResultLine() {
        start(FakePlugin.of("A"));
        assertEquals("[PlugMan] 할 일이 없습니다.", f.ask("enable all"));
        assertEquals(List.of("PLUGMAN-RESULT op=enable plugin=all ok=true rolledBack=false ms=0"), f.results);
        assertEquals(List.of(), f.core.reports().last(20));
    }

    // ---- 16 ----

    @Test
    void noActorIsKeptWhenItsOperationWaitsBreaksOrIsRefused() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        var held = new Object() {
            TestActor actor = TestActor.admin();
        };
        for (var command : List.of("disable A", "disable A", "enable B", "load ../x", "reload nobody", "enable all", "unload A")) f.run(held.actor, command);
        f.tasks.runUntilIdle();
        f.platform.engine().holdPrepare("B");
        f.run(held.actor, "reload B");
        f.run(held.actor, "reload B");
        f.tasks.runUntilIdle();
        f.tasks.callMain(() -> {
            f.core.close();
            return null;
        });
        f.platform.engine().releasePrepare("B");
        f.tasks.runUntilIdle();
        var reference = new WeakReference<>(held.actor);
        held.actor = null;
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && reference.get() != null; ) {
            System.gc();
            Thread.sleep(20);
        }
        assertNull(reference.get());
    }
}
