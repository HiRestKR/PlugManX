package kr.hirest.plugman.core.wire;

import kr.hirest.plugman.core.command.CoreFixture;
import kr.hirest.plugman.core.leak.LeakTracker;
import kr.hirest.plugman.core.model.DependentsMode;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.OpOptions;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.platform.UnloadTicket;
import kr.hirest.plugman.core.testkit.FakePlatform;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartAndLeakTest {
    private static final PluginId A = new PluginId("A");
    private static final OpOptions PLAIN = new OpOptions(false, false, DependentsMode.LINKED);
    @TempDir
    Path root;

    @org.junit.jupiter.api.AfterEach
    void closeCores() {
        CoreFixture.closeAll();
    }


    private static final class Loader extends ClassLoader {
    }

    private static UnloadTicket ticket(ClassLoader loader) {
        return new UnloadTicket(A, "1.0", Path.of("A.jar"), List.of(new WeakReference<>(loader)), List.of(), List.of());
    }

    @Test
    void quickUnloadsOfOnePluginHaveTheirOwnKeys() {
        var platform = FakePlatform.server(root);
        var tracker = new LeakTracker(platform.tasks(), platform.leakProbe(), count -> List.of(), platform.clock());
        var leaks = new LeakReports(tracker, null, platform.tasks(), line -> {
        });
        var loaders = List.of(new Loader(), new Loader(), new Loader());
        var first = leaks.track(ticket(loaders.get(0))).orElseThrow();
        var sameInstant = leaks.track(ticket(loaders.get(1))).orElseThrow();
        platform.clock().advance(Duration.ofMillis(1));
        var later = leaks.track(ticket(loaders.get(2))).orElseThrow();
        assertNotEquals(first, sameInstant);
        assertNotEquals(sameInstant, later);
        assertEquals(1, sameInstant.nth());
        assertEquals(platform.clock().instant(), later.unloadedAt());
        assertTrue(leaks.track(new UnloadTicket(A, "1", Path.of("A.jar"), List.of(), List.of(), List.of())).isEmpty());
    }

    @Test
    void aSuspectIsToldOnceWithItsReport() throws Exception {
        var platform = FakePlatform.server(root);
        var messages = new kr.hirest.plugman.core.config.Messages(platform.dataDirectory(), platform.clock(), reason -> {
        });
        var reports = new kr.hirest.plugman.core.report.Reports(root, root.resolve("reports"), platform.tasks(), messages, platform.clock(),
            ZoneOffset.UTC, () -> new kr.hirest.plugman.core.config.ConfigValues.Reports(10, 10), reason -> {
        });
        // canaries that were collected at once
        var tracker = new LeakTracker(platform.tasks(), platform.leakProbe(),
            count -> List.of(new WeakReference<>(null), new WeakReference<>(null)), platform.clock());
        var told = new ArrayList<String>();
        var leaks = new LeakReports(tracker, reports, platform.tasks(), line -> told.add(messages.plain(line)));
        var held = new Loader();
        var key = leaks.track(ticket(held)).orElseThrow();
        leaks.watch("20260101-000000-000", List.of(key));
        platform.tasks().advance(Duration.ofMinutes(400));
        assertEquals(List.of("내린 플러그인이 메모리에 남아 있습니다: A 1.0, 보고서 20260101-000000-000"), told);
        assertFalse(held.toString().isEmpty());
    }

    @Test
    void aBundleThatComesLateKeepsTheNotesOfTheOthers() throws Exception {
        var f = CoreFixture.server(root, FakePlugin.of("A")).start();
        f.ask("reload A");
        var id = f.core.reports().last(1).getFirst().id();
        var tracker = new LeakTracker(f.tasks, f.platform.leakProbe(), count -> List.of(), f.platform.clock());
        var leaks = new LeakReports(tracker, f.core.reports(), f.tasks, line -> {
        });
        var gone = new UnloadTicket(new PluginId("X"), "1", Path.of("X.jar"), List.of(new WeakReference<>(null)), List.of(), List.of());
        var late = new UnloadTicket(new PluginId("Y"), "1", Path.of("Y.jar"), List.of(new WeakReference<>(null)), List.of(), List.of());
        leaks.watch(id, List.of(leaks.track(gone).orElseThrow()));
        f.tasks.advance(Duration.ofMinutes(400));
        leaks.watch(id, List.of(leaks.track(late).orElseThrow()));
        f.tasks.advance(Duration.ofMinutes(1));
        assertEquals(List.of("X", "Y"), f.core.reports().last(1).getFirst().leaks().stream().map(note -> note.id().name()).sorted().toList());
    }

    @Test
    void aReportThatTheSchedulerRefusesIsWrittenAtOnce() throws Exception {
        var platform = FakePlatform.server(root);
        var refusing = new kr.hirest.plugman.core.platform.Tasks() {
            @Override
            public void main(Runnable r) {
                throw new IllegalStateException("disabled");
            }

            @Override
            public void async(Runnable r) {
                throw new IllegalStateException("disabled");
            }

            @Override
            public void asyncLater(Duration d, Runnable r) {
                throw new IllegalStateException("disabled");
            }

            @Override
            public boolean onMain() {
                return false;
            }
        };
        var messages = new kr.hirest.plugman.core.config.Messages(platform.dataDirectory(), platform.clock(), reason -> {
        });
        var reports = new kr.hirest.plugman.core.report.Reports(root, root.resolve("reports"), refusing, messages, platform.clock(),
            ZoneOffset.UTC, () -> new kr.hirest.plugman.core.config.ConfigValues.Reports(10, 10), reason -> {
        });
        var tracker = new LeakTracker(refusing, platform.leakProbe(), count -> List.of(), platform.clock());
        var links = new ReportLinks(reports, new LeakReports(tracker, reports, refusing, line -> {
        }), List::of, refusing);
        var plan = unplanned();
        var result = new kr.hirest.plugman.core.model.Result(Op.UNLOAD, true, Map.of(A, kr.hirest.plugman.core.model.Outcome.DONE), List.of(), false,
            List.of(), List.of(), List.of(), List.of(), List.of(), 0, 0, platform.clock().instant());
        var wait = links.expect(plan);
        links.write(plan, result);
        var ref = wait.report.getNow(Optional.empty()).orElseThrow();
        assertTrue(ref.saved().join());
        assertTrue(Files.exists(ref.text()));
        assertEquals(List.of(ref.id()), reports.last(20).stream().map(report -> report.id()).toList(), "held once");
        var lost = links.expect(plan);
        links.finished(lost, result);
        assertTrue(lost.report.isDone(), "nobody waits for a TRACK that cannot come");
    }

    private Plan plan(CoreFixture f, Op op) throws Exception {
        var future = f.core.planner().plan(op, List.of(A), false, PLAIN);
        for (var end = System.nanoTime() + 30_000_000_000L; System.nanoTime() < end && !future.isDone(); ) {
            f.tasks.tick();
            f.tasks.runAsync();
        }
        return future.get(60, TimeUnit.SECONDS);
    }

    private static Plan unplanned() {
        return new Plan(Op.UNLOAD, List.of(A), false, PLAIN, List.of(A), List.of(), Map.of(), List.of(), List.of(), List.of(),
            Optional.empty(), "x");
    }

    @Test
    void aLaunchBeforeReadyRunsAfterIt() throws Exception {
        var f = CoreFixture.server(root, FakePlugin.of("A")).startOnly();
        var first = f.core.launcher().launch(unplanned());
        var second = f.core.launcher().launch(unplanned());
        assertEquals(List.of(0, 1), List.of(first.ahead(), second.ahead()));
        assertFalse(f.core.operations().busy());
        var planned = f.core.launcher().plan(Op.RELOAD, List.of(A), false, PLAIN);
        assertFalse(first.result().isDone() || planned.isDone());
        f.tasks.runUntilIdle();
        // its fingerprint is none, so it got as far as GATE
        assertFalse(first.result().get(60, TimeUnit.SECONDS).success());
        assertTrue(second.result().isDone());
        assertTrue(planned.get(60, TimeUnit.SECONDS).refusal().isEmpty());
        assertTrue(f.core.store().running(A).isPresent());
        assertTrue(f.results.size() == 2, f.results.toString());
        f.platform.assertClean();
    }

    @Test
    void aWaitingLaunchCanBeCancelled() {
        var f = CoreFixture.server(root, FakePlugin.of("A")).startOnly();
        var launch = f.core.launcher().launch(unplanned());
        launch.result().cancel(false);
        f.tasks.runUntilIdle();
        assertEquals(List.of(), f.results);
        assertTrue(launch.report().join().isEmpty());
    }

    @Test
    void closeBeforeReadyRefusesWhatWaits() throws Exception {
        var f = CoreFixture.server(root, FakePlugin.of("A")).startOnly();
        var launch = f.core.launcher().launch(unplanned());
        var planned = f.core.launcher().plan(Op.RELOAD, List.of(A), false, PLAIN);
        var load = f.core.launcher().planLoad("A", PLAIN);
        f.core.close();
        assertTrue(launch.result().join().failures().getFirst().message().contains("종료"));
        assertTrue(planned.join().refusal().orElseThrow().key().path().equals("error.stopping"));
        assertTrue(load.join().refusal().isPresent());
        f.tasks.runUntilIdle();
        assertEquals(PluginState.ENABLED, f.platform.state("A"));
        f.platform.assertClean();
    }

    @Test
    void closeStopsTheStartWhereverItIs(@TempDir Path other) throws Exception {
        // nothing has run yet
        var early = CoreFixture.server(root, FakePlugin.of("A")).startOnly();
        early.core.close();
        early.tasks.runUntilIdle();
        assertEquals(List.of(), early.console);
        assertTrue(early.core.store().running(A).isEmpty());
        // the store was read, the plugins not yet listed
        for (var rounds = 1; rounds <= 2; rounds++) {
            var dir = Files.createDirectories(other.resolve("r" + rounds));
            var f = CoreFixture.server(dir, FakePlugin.of("A")).startOnly();
            f.tasks.runAsync();
            if (rounds == 2) f.tasks.tick();
            f.core.close();
            f.tasks.runUntilIdle();
            assertTrue(f.core.store().running(A).isEmpty(), "captured after close, round " + rounds);
            assertEquals(List.of(), f.core.files().loadableNames());
            f.platform.assertClean();
        }
    }

    @Test
    void aPlanThatWasMadeStillRunsAfterTheStart() throws Exception {
        var f = CoreFixture.server(root, FakePlugin.of("A")).start();
        var launch = f.core.launcher().launch(plan(f, Op.UNLOAD));
        f.tasks.runUntilIdle();
        assertTrue(launch.result().join().success());
    }
}
