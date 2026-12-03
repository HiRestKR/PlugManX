package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The re-check of package C3 (10b): N1 and N3 to N9, a failed ENABLE, and what shutdown does inline.
 */
class RecheckOpsTest {
    private static final PluginId A = new PluginId("A");

    @TempDir
    Path root;
    private OpsFixture f;

    private void start(FakePlugin... plugins) {
        f = new OpsFixture(root, plugins);
    }

    @AfterEach
    void clean() {
        f.close();
        f.platform.assertClean();
    }

    private Path plugins() {
        return f.platform.pluginsDirectory();
    }

    private Path update(String file, FakePlugin plugin) {
        return plugin.write(f.platform.updateDirectory().orElseThrow().resolve(file));
    }

    private UpdateFiles files() {
        return new UpdateFiles(f.store, plugins(), f.platform.updateDirectory(), f.platform.dataDirectory(), f.console::add, f.platform.inspector());
    }

    private List<String> jarsOf(String prefix) throws IOException {
        try (Stream<Path> all = Files.list(plugins())) {
            return all.map(p -> p.getFileName().toString()).filter(n -> n.startsWith(prefix) && n.endsWith(".jar")).sorted().toList();
        }
    }

    private String consoleText() {
        return f.console.stream().map(f.messages::plain).reduce("", (a, b) -> a + "\n" + b);
    }

    // ---- N1 ----

    @Test
    void anUpdateThatKeepsTheNameOfAJarThatStayedAfterARollbackReplacesIt() throws Exception {
        start();
        var stayed = FakePlugin.of("A").version("2.0").write(plugins().resolve("A-2.jar"));
        var fixed = update("A-2.jar", FakePlugin.of("A").version("2.1"));
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, fixed), "A");
        files().install(plan, Map.of(A, plugins().resolve("A.jar")));
        assertEquals(List.of("A-2.jar"), jarsOf("A"));
        assertEquals("2.1", FakePlugin.read(stayed).version());
    }

    @Test
    void anUpdateWithAnotherNameDisplacesTheJarThatStayedAfterARollback() throws Exception {
        start();
        FakePlugin.of("A").version("2.0").write(plugins().resolve("A-2.jar"));
        var next = update("A-3.jar", FakePlugin.of("A").version("3.0"));
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, next), "A");
        files().install(plan, Map.of(A, plugins().resolve("A.jar")));
        assertEquals(List.of("A-3.jar"), jarsOf("A"), "two jars of A would both load at the next start");
    }

    @Test
    void afterARolledBackRenamedUpdateTheNextUpdateWorksAndLeavesOneJar() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var broken = update("A-2.jar", FakePlugin.of("A").version("2.0"));
        f.engine.failOn(Step.LOAD, "A").version("2.0").always();
        var first = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, broken), "A"));
        assertTrue(first.rolledBack());
        assertEquals(List.of("A-2.jar"), jarsOf("A"));
        var running = f.tasks.callMain(() -> f.platform.plugin(A).orElseThrow());
        assertEquals(plugins().resolve("A-2.jar").toAbsolutePath().normalize(), f.store.origin(running));
        var fixed = update("A-3.jar", FakePlugin.of("A").version("3.0"));
        var second = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, fixed), "A"));
        assertTrue(second.success(), second.failures().toString());
        assertEquals(List.of("A-3.jar"), jarsOf("A"));
    }

    // ---- N3 ----

    @Test
    void aRunningJarOutsidePluginsRefusesTheUpdate() throws Exception {
        start();
        var outside = FakePlugin.of("A").write(Files.createDirectories(root.resolve("elsewhere")).resolve("A.jar"));
        var fixed = update("A.jar", FakePlugin.of("A").version("2.0"));
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, fixed), "A");
        var files = files();
        assertThrows(UpdateFiles.UpdateException.class, () -> files.install(plan, Map.of(A, outside)));
        assertTrue(Files.exists(fixed), "the update stays where it was");
        assertEquals(List.of(), jarsOf("A"));
        assertTrue(Files.exists(outside));
    }

    // ---- N4 ----

    @Test
    void aShutdownInsideTheStepsAfterTheGateLetsTheOuterStepFinish() throws Exception {
        start(FakePlugin.of("A"));
        f.platform.stopping(false);
        f.state.onOpen = () -> f.ops.shutdown();
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        var result = f.finish(future);
        assertEquals(Map.of(A, Outcome.DONE), result.outcomes(), result.failures().toString());
        assertEquals(1, f.platform.log().lines("load").size());
        assertEquals(1, f.platform.log().lines("finish").size());
    }

    // ---- N5 ----

    @Test
    void anUndoThatCannotWriteTheOldJarLeavesTheUpdateWhereItIsAndSaysSo() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var fixed = update("A-2.jar", FakePlugin.of("A").version("2.0"));
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, fixed), "A");
        var files = files();
        files.install(plan, Map.of(A, plugins().resolve("A.jar")));
        assertEquals(List.of("A-2.jar"), jarsOf("A"));
        Files.createDirectories(plugins().resolve("A.jar.plugman-part"));
        files.undo(Duration.ofSeconds(2));
        assertTrue(Files.exists(plugins().resolve("A-2.jar")), "the new jar is the only one left; it stays");
        assertFalse(Files.exists(fixed));
        assertTrue(consoleText().contains(plugins().resolve("A-2.jar").toString()), consoleText());
    }

    // ---- N6 ----

    @Test
    void aCancelInTheWindowBeforeSaveIsNotLost() throws Exception {
        start(FakePlugin.of("A"));
        var holder = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<kr.hirest.plugman.core.model.Result>>();
        f.onHook = name -> {
            if (name.equals("askUnload")) f.ops.cancel(holder.get());
        };
        holder.set(f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A")));
        var result = f.finish(holder.get());
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertEquals(0, f.platform.log().lines("unload").size());
    }

    // ---- N8 ----

    @Test
    void anInstallLeavesAMarkerUntilTheUpdateIsReleasedOrTakenBack() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var marker = f.platform.dataDirectory().resolve("plugins.move");
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update("A-2.jar", FakePlugin.of("A").version("2.0"))), "A");
        var files = files();
        files.install(plan, Map.of(A, plugins().resolve("A.jar")));
        assertTrue(Files.exists(marker));
        files.release();
        assertFalse(Files.exists(marker));
        var again = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update("A-3.jar", FakePlugin.of("A").version("3.0"))), "A");
        var second = files();
        second.install(again, Map.of(A, plugins().resolve("A-2.jar")));
        assertTrue(Files.exists(marker));
        second.undo(Duration.ofSeconds(2));
        assertFalse(Files.exists(marker));
    }

    @Test
    void aMarkerAfterACrashBetweenTheMoveAndTheDeleteOfTheOldJarIsCompleted() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update("A-2.jar", FakePlugin.of("A").version("2.0"))), "A");
        files().install(plan, Map.of(A, plugins().resolve("A.jar")));
        FakePlugin.of("A").write(plugins().resolve("A.jar"));
        assertEquals(List.of("A-2.jar", "A.jar"), jarsOf("A"));
        f.console.clear();
        UpdateRecovery.run(f.store, f.platform.dataDirectory(), f.console::add);
        assertEquals(List.of("A-2.jar"), jarsOf("A"));
        assertFalse(Files.exists(f.platform.dataDirectory().resolve("plugins.move")));
        assertEquals(1, f.console.size());
        assertEquals(MessageKey.STORE_UPDATE_COMPLETED, f.console.getFirst().key());
        assertEquals(List.of("A", "A.jar"), f.console.getFirst().args());
    }

    @Test
    void aMarkerThatCannotBeReadIsReportedInKorean() throws Exception {
        start(FakePlugin.of("A"));
        Files.createDirectories(f.platform.dataDirectory());
        Files.writeString(f.platform.dataDirectory().resolve("plugins.move"), "not a marker");
        f.console.clear();
        UpdateRecovery.run(f.store, f.platform.dataDirectory(), f.console::add);
        assertEquals(1, f.console.size());
        assertEquals(MessageKey.STORE_UPDATE_MARKER_UNREADABLE, f.console.getFirst().key());
    }

    @Test
    void aMarkerAfterACrashWhileTakingTheUpdateBackRestoresTheOldJar() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var fixed = update("A-2.jar", FakePlugin.of("A").version("2.0"));
        var plan = f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, fixed), "A");
        files().install(plan, Map.of(A, plugins().resolve("A.jar")));
        Files.move(plugins().resolve("A-2.jar"), fixed);
        assertEquals(List.of(), jarsOf("A"));
        f.console.clear();
        UpdateRecovery.run(f.store, f.platform.dataDirectory(), f.console::add);
        assertEquals(List.of("A.jar"), jarsOf("A"));
        assertEquals("1.0", FakePlugin.read(plugins().resolve("A.jar")).version());
        assertTrue(Files.exists(fixed));
        assertEquals(1, f.console.size());
        assertEquals(MessageKey.STORE_UPDATE_RESTORED, f.console.getFirst().key());
        assertEquals(List.of("A", "A.jar"), f.console.getFirst().args());
    }

    // ---- N9 ----

    @Test
    void aConsoleThatThrowsNeverLosesTheResult() throws Exception {
        start(FakePlugin.of("A"));
        f.consoleFailure = new IllegalStateException("console");
        f.platform.hooks().failBefore(new IllegalStateException("hook"));
        var result = f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        assertTrue(result.at() != null);
        assertFalse(f.ops.busy(), "the slot is free again");
    }

    // ---- failed ENABLE ----

    @Test
    void aFailedEnableDoesNotClaimThatAnOldJarIsNotStored() throws Exception {
        start();
        f.platform.disabled(FakePlugin.of("A"));
        f.engine.failOn(Step.LOAD, "A").always();
        var result = f.run(f.plan(Op.ENABLE, OpsFixture.PLAIN, "A"));
        assertFalse(result.success());
        var notStored = f.messages.plain(MessageKey.FAILURE_NOT_STORED, "A");
        assertTrue(result.failures().stream().noneMatch(failure -> failure.message().equals(notStored)), result.failures().toString());
        assertEquals(Map.of(A, Outcome.DOWN), result.outcomes());
    }

    // ---- shutdown ----

    @Test
    void shutdownDoesNotHashOrCaptureButStillWritesTheReport() throws Exception {
        start(FakePlugin.of("A"));
        var future = f.ops.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"));
        while (!future.isDone()) {
            f.tasks.runAsync();
            f.tasks.tick();
        }
        assertEquals(0, f.reports.size(), "the track has not run yet");
        f.platform.stopping(false);
        f.tasks.asMain(() -> {
            f.ops.shutdown();
            return null;
        });
        assertEquals(1, f.reports.size());
        assertEquals(Optional.empty(), f.store.running(A), "nothing was hashed or captured while PlugManX stops");
    }
}
