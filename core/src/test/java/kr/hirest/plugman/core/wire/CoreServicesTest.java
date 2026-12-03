package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.command.TestActor;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.SelfCheck;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreServicesTest {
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

    private Plan plan(Op op, boolean all, String... names) throws Exception {
        return get(f.core.planner().plan(op, List.of(names).stream().map(PluginId::new).toList(), all, PLAIN));
    }

    private <T> T get(CompletableFuture<T> future) throws Exception {
        f.tasks.runUntilIdle();
        return future.get(60, TimeUnit.SECONDS);
    }

    @Test
    void theStartRecordsAndStoresWhatRuns() {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B"));
        f.platform.disabled(FakePlugin.of("Dead")).protect("B");
        f.startOnly();
        assertFalse(f.core.ready().isDone());
        f.tasks.runUntilIdle();
        assertTrue(f.core.ready().isDone());
        assertTrue(f.core.store().running(new PluginId("A")).isPresent());
        assertTrue(f.core.store().running(new PluginId("B")).isEmpty(), "protected");
        assertTrue(f.core.store().running(new PluginId("Dead")).isEmpty(), "not running");
        assertTrue(Files.exists(root.resolve("plugins/PlugManX/config.yml")));
        assertTrue(f.console.stream().anyMatch(line -> line.contains("준비 완료")), f.console.toString());
        assertEquals(List.of("Dead.jar"), f.core.files().scan().stream().map(file -> file.fileName()).filter(name -> name.startsWith("D")).toList());
    }

    @Test
    void missingInternalsRefuseEveryPlanAndNothingElse() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"));
        f.platform.selfCheck(new SelfCheck(false, List.of("foo", "bar"), List.of(), "fake"));
        f.start();
        assertTrue(f.console.stream().anyMatch(line -> line.contains("foo, bar")));
        assertTrue(plan(Op.RELOAD, false, "A").refusal().orElseThrow().args().contains("foo, bar"));
        assertTrue(f.ask("list").contains("A"));
    }

    @Test
    void aReloadGoesThroughWithReportAndLeakState() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A")).start();
        f.platform.install(FakePlugin.of("A").version("2.0"));
        var launch = f.core.launcher().launch(plan(Op.RELOAD, false, "A"));
        assertEquals(0, launch.ahead());
        var result = get(launch.result());
        assertTrue(result.success());
        assertEquals("2.0", f.platform.version("A"));
        var ref = launch.report().get(60, TimeUnit.SECONDS).orElseThrow();
        assertTrue(Files.exists(ref.text()));
        assertEquals(1, f.core.reports().last(20).size());
        assertEquals(1, f.core.leaks().entries().size());
        assertTrue(f.results.getFirst().startsWith("PLUGMAN-RESULT op=reload plugin=A ok=true"));
        f.tasks.advance(Duration.ofMinutes(400));
        assertEquals(1, f.core.reports().last(1).getFirst().leaks().size(), "the verdict is written into the report");
        assertTrue(f.ask(TestActor.console(), "report").contains("내린 플러그인의 메모리 상태"));
        assertTrue(f.ask(TestActor.console(), "report a").contains("A"));
        assertTrue(f.ask(TestActor.console(), "report last 2").startsWith("- " + ref.id() + ": 다시 불러오기 A, 성공"));
        assertTrue(f.ask(TestActor.console(), "report " + ref.id()).startsWith("다시 불러오기 A"));
        assertTrue(f.ask(TestActor.console(), "report leaks").contains("A 1.0"));
    }

    @Test
    void aFailedReloadComesBackFromTheStore() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A")).start();
        f.platform.install(FakePlugin.of("A").version("2.0"));
        f.platform.engine().failOn(Step.ENABLE, "A").version("2.0");
        var result = get(f.core.launcher().launch(plan(Op.RELOAD, false, "A")).result());
        assertTrue(result.rolledBack(), result.toString());
        assertEquals("1.0", f.platform.version("A"));
    }

    @Test
    void stateIsHandedOverAndRejectionsReachTheConsole() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A")).start();
        f.platform.hooks().keeper("A", writer -> {
            writer.put("n", 5);
            try {
                writer.put("bad", this);
            } catch (IllegalArgumentException expected) {
                // the plugin catches it, the console still hears of it
            }
        });
        var result = get(f.core.launcher().launch(plan(Op.RELOAD, false, "A")).result());
        assertTrue(result.success());
        assertTrue(f.console.stream().anyMatch(line -> line.contains("bad")), f.console.toString());
        assertTrue(f.core.state().reader(new PluginId("A")).isEmpty(), "closed with the operation");
    }

    @Test
    void allHasOneReportOfTheWhole() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B"), FakePlugin.of("C")).start();
        var launch = f.core.launcher().launch(plan(Op.RELOAD, true));
        var result = get(launch.result());
        assertEquals(3, result.outcomes().values().stream().filter(Outcome.DONE::equals).count());
        assertTrue(launch.report().get(60, TimeUnit.SECONDS).isPresent());
        var reports = f.core.reports().last(20);
        assertEquals(1, reports.size());
        assertEquals(3, reports.getFirst().result().outcomes().size());
        f.tasks.advance(Duration.ofMinutes(400));
        assertEquals(3, f.core.reports().last(1).getFirst().leaks().size());
    }

    @Test
    void aSlowPlanIsNotOvertaken() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B")).start();
        var slow = new CompletableFuture<Plan>();
        var asked = new java.util.ArrayList<String>();
        var first = f.core.launcher().submit(request("A", () -> slow, asked));
        var second = f.core.launcher().submit(request("B", () -> f.core.planner().plan(Op.DISABLE, List.of(new PluginId("B")), false, PLAIN), asked));
        assertEquals(List.of(0, 1), List.of(first.ahead(), second.ahead()));
        f.tasks.runUntilIdle();
        assertEquals(List.of(), asked);
        f.core.planner().plan(Op.DISABLE, List.of(new PluginId("A")), false, PLAIN).thenAccept(slow::complete);
        assertTrue(get(first.result()).success());
        assertTrue(get(second.result()).success());
        assertEquals(List.of("A", "B"), asked);
        assertEquals(0, f.core.launcher().launch(plan(Op.ENABLE, false, "A")).ahead());
        f.tasks.runUntilIdle();
    }

    @Test
    void whatIsNotRunIsCancelledAndWhatIsWithdrawnIsNotPlanned() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B")).start();
        var slow = new CompletableFuture<Plan>();
        var asked = new java.util.ArrayList<String>();
        var first = f.core.launcher().submit(request("A", () -> slow, asked));
        var gone = f.core.launcher().submit(request("B", () -> CompletableFuture.failedFuture(new AssertionError("planned")), asked));
        var last = f.core.launcher().submit(request("no", () -> f.core.planner().plan(Op.DISABLE, List.of(new PluginId("B")), false, PLAIN), asked));
        gone.result().cancel(false);
        first.result().cancel(false);
        f.tasks.runUntilIdle();
        assertEquals(List.of("no"), asked);
        assertTrue(last.result().isCancelled());
        assertTrue(first.report().join().isEmpty() && gone.report().join().isEmpty() && last.report().join().isEmpty());
        var broken = f.core.launcher().submit(request("x", () -> {
            throw new IllegalStateException("boom");
        }, asked));
        assertFalse(get(broken.result()).success());
        assertEquals(PluginState.ENABLED, f.platform.state("B"));
    }

    @Test
    void anOperationStartedDirectlyMeanwhileMakesTheHeadPlanAgain() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A"), FakePlugin.of("B")).start();
        var slow = new CompletableFuture<Plan>();
        var asked = new java.util.ArrayList<String>();
        var plans = new java.util.ArrayDeque<CompletableFuture<Plan>>(List.of(slow));
        var old = plan(Op.DISABLE, false, "B");
        var direct = plan(Op.DISABLE, false, "A");
        var head = f.core.launcher().submit(request("B", () -> plans.isEmpty()
            ? f.core.planner().plan(Op.DISABLE, List.of(new PluginId("B")), false, PLAIN) : plans.poll(), asked));
        var other = f.core.operations().run(direct);
        slow.complete(old);
        assertEquals(List.of(), asked);
        assertTrue(get(other).success());
        assertTrue(get(head.result()).success());
        assertEquals(List.of("B"), asked);
    }

    private static Launcher.Request request(String name, java.util.function.Supplier<CompletableFuture<Plan>> plan, List<String> asked) {
        return new Launcher.Request() {
            @Override
            public CompletableFuture<Plan> plan() {
                return plan.get();
            }

            @Override
            public Plan refused(kr.hirest.plugman.core.model.Reason reason) {
                return Launcher.refused(Op.DISABLE, List.of(new PluginId(name)), false, PLAIN, reason);
            }

            @Override
            public boolean planned(Plan plan) {
                asked.add(name);
                return !name.equals("no");
            }
        };
    }

    @Test
    void closeEndsARunningOperationAndWritesItsReport() throws Exception {
        f = CoreFixture.server(root, FakePlugin.of("A")).start();
        f.platform.engine().quiet("A", false, false, false, false, false, false).mayLoadUnquiet();
        var launch = f.core.launcher().launch(plan(Op.RELOAD, false, "A"));
        while (f.platform.state("A") == PluginState.ENABLED) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertFalse(launch.result().isDone());
        f.tasks.callMain(() -> {
            f.core.close();
            assertTrue(launch.result().isDone());
            assertTrue(Files.exists(launch.report().join().orElseThrow().text()), "on disk before close returns");
            return null;
        });
        f.tasks.runUntilIdle();
        var late = f.core.launcher().launch(launchable());
        assertFalse(late.result().join().success());
    }

    private Plan launchable() throws Exception {
        return plan(Op.DISABLE, false, "A");
    }
}
