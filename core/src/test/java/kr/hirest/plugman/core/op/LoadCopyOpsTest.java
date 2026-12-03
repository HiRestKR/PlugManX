package kr.hirest.plugman.core.op;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.Outcome;
import kr.hirest.plugman.core.model.Plan;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.testkit.FakePlugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract A22: a plugin whose jar holds a bundled datapack loads from a uniquely named copy, and every copy is deleted
 * once nothing uses it.
 */
class LoadCopyOpsTest {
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

    private Plan reload(String... datapackOf) {
        return withDatapack(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A"), datapackOf);
    }

    private Plan withDatapack(Plan p, String... names) {
        var findings = Arrays.stream(names).map(n -> new FeatureFinding(new PluginId(n), Feature.DATAPACK, Support.WORKS, "pack")).toList();
        return f.stamped(new Plan(p.op(), p.targets(), p.all(), p.options(), p.unloadOrder(), p.loadOrder(), p.jars(), findings,
            p.skipped(), p.risks(), p.refusal(), ""));
    }

    private List<Path> copies() throws IOException {
        var loads = f.platform.dataDirectory().resolve("jars").resolve("loads");
        if (!Files.exists(loads)) return List.of();
        try (Stream<Path> all = Files.walk(loads)) {
            return all.filter(p -> p.getFileName().toString().endsWith(".jar")).toList();
        }
    }

    private Path inPlugins(String file) {
        return f.platform.pluginsDirectory().resolve(file);
    }

    private boolean fromCopy(Path jar) {
        return jar.startsWith(f.platform.dataDirectory().resolve("jars").resolve("loads"));
    }

    @Test
    void aDatapackPluginLoadsFromACopyWhoseNameIsUniqueOnTwoReloadsInARow() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        assertTrue(f.run(reload("A")).success());
        var first = f.platform.jar("A");
        assertTrue(fromCopy(first), "loaded from " + first);
        assertEquals(List.of(first), copies());
        assertTrue(f.run(reload("A")).success());
        var second = f.platform.jar("A");
        assertTrue(fromCopy(second));
        assertFalse(first.getFileName().equals(second.getFileName()), "the same name would reuse the zip file system");
        assertEquals(List.of(second), copies(), "the copy of the unloaded instance is gone");
        assertEquals(inPlugins("A.jar").toAbsolutePath().normalize(), f.store.origin(f.tasks.callMain(() -> f.platform.plugin(A).orElseThrow())));
    }

    @Test
    void aPlanWithoutADatapackFindingNeverCopies() throws Exception {
        start(FakePlugin.of("A"), FakePlugin.of("B"));
        f.capture("A");
        assertTrue(f.run(reload("B")).success(), "a finding of another plugin does not count");
        assertEquals(inPlugins("A.jar"), f.platform.jar("A"));
        assertTrue(f.run(f.plan(Op.RELOAD, OpsFixture.PLAIN, "A")).success());
        assertEquals(inPlugins("A.jar"), f.platform.jar("A"));
        assertEquals(List.of(), copies());
        assertTrue(f.engine.prepared().stream().noneMatch(p -> fromCopy(p.jar())));
    }

    @Test
    void aPluginThatRunsFromACopyIsCapturedWithTheOriginInPlugins() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        assertTrue(f.run(reload("A")).success());
        var running = f.store.running(A).orElseThrow();
        assertEquals(inPlugins("A.jar").toAbsolutePath().normalize(), running.origin());
        assertTrue(f.store.missing(A).isEmpty());
        assertFalse(f.store.deleteLoadCopy(f.platform.jar("A")), "the plugin runs from it");
        assertTrue(Files.exists(f.platform.jar("A")));
    }

    @Test
    void aFailedPrepareLeavesNoCopy() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.failOn(Step.PREPARE, "A");
        var result = f.run(reload("A"));
        assertFalse(result.success());
        assertEquals(List.of(), copies());
    }

    @Test
    void aCopyThatCannotBeMadeIsTheMembersPrepareProblem() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var loads = f.platform.dataDirectory().resolve("jars").resolve("loads");
        var blocked = Files.walk(loads).filter(Files::isDirectory).toList();
        Files.delete(blocked.getLast());
        Files.write(blocked.getLast(), new byte[1]);
        var result = f.run(reload("A"));
        assertFalse(result.success());
        assertEquals(Map.of(A, Outcome.UNTOUCHED), result.outcomes());
        assertEquals(0, f.platform.log().lines("prepare").size(), "nothing was asked of the engine");
        assertEquals(0, f.platform.log().lines("unload").size());
    }

    @Test
    void aStalePlanDiscardsTheCopy() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> f.platform.log().lines("prepare").size() == 1);
        Files.setLastModifiedTime(inPlugins("A.jar"), java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
        f.engine.releasePrepare("A");
        var result = f.finish(future);
        assertFalse(result.success());
        assertEquals(1, f.engine.prepared().size());
        assertEquals(1, f.engine.prepared().getFirst().discards());
        assertEquals(List.of(), copies());
    }

    @Test
    void cancellingWhileThePrepareHangsDeletesTheCopyWhenItArrives() throws Exception {
        start(FakePlugin.of("A"));
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> f.platform.log().lines("prepare").size() == 1);
        assertTrue(f.ops.cancel(future));
        f.tasks.runUntilIdle();
        f.engine.releasePrepare("A");
        f.tasks.runUntilIdle();
        assertEquals(1, f.engine.prepared().getFirst().discards());
        assertEquals(List.of(), copies());
    }

    @Test
    void aFailedLoadLeavesNoCopyAndARollbackOfAPaperPluginLoadsACopy() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0"));
        f.engine.failOn(Step.LOAD, "A").version("2.0").always();
        var plan = withDatapack(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"), "A");
        var result = f.run(plan);
        assertFalse(result.success());
        assertTrue(result.rolledBack());
        var running = f.platform.jar("A");
        assertTrue(fromCopy(running), "the old jar loaded from a copy of the stored file");
        assertEquals("1.0", f.platform.version("A"));
        assertEquals(List.of(running), copies(), "the copy of the failed new jar is gone");
        var stored = f.store.running(A).orElseThrow();
        assertEquals(inPlugins("A.jar").toAbsolutePath().normalize(), stored.origin());
        assertEquals("1.0", stored.version());
    }

    @Test
    void aRollbackOfABukkitPluginLoadsTheStoredFileItself() throws Exception {
        start(FakePlugin.of("A").kind(PluginKind.BUKKIT));
        f.capture("A");
        var update = f.platform.installUpdate(FakePlugin.of("A").version("2.0").kind(PluginKind.BUKKIT));
        f.engine.failOn(Step.LOAD, "A").version("2.0").always();
        var result = f.run(withDatapack(f.plan(Op.RELOAD, OpsFixture.PLAIN, false, Map.of(A, update), "A"), "A"));
        assertTrue(result.rolledBack());
        assertEquals(f.store.running(A).orElseThrow().path(), f.platform.jar("A"));
        assertEquals(List.of(), copies());
    }

    @Test
    void theCopyOfAnUnloadedPluginIsDeletedWhenTheOperationIsOver() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        assertTrue(f.run(reload("A")).success());
        var copy = f.platform.jar("A");
        assertTrue(Files.exists(copy));
        assertTrue(f.run(f.plan(Op.UNLOAD, OpsFixture.PLAIN, "A")).success());
        assertFalse(Files.exists(copy));
        assertEquals(List.of(), copies());
    }

    @Test
    void aDisabledPluginKeepsTheCopyItIsListedWith() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        assertTrue(f.run(reload("A")).success());
        var copy = f.platform.jar("A");
        assertTrue(f.run(f.plan(Op.DISABLE, OpsFixture.PLAIN, "A")).success());
        assertTrue(Files.exists(copy));
        assertEquals(inPlugins("A.jar").toAbsolutePath().normalize(), f.store.origin(f.tasks.callMain(() -> f.platform.plugin(A).orElseThrow())));
    }

    @Test
    void shutdownWhilePreparingDeletesTheCopy() throws Exception {
        start(FakePlugin.of("A"));
        f.capture("A");
        f.engine.holdPrepare("A");
        var future = f.ops.run(reload("A"));
        f.until(() -> f.platform.log().lines("prepare").size() == 1);
        f.platform.stopping(false);
        f.tasks.asMain(() -> {
            f.ops.shutdown();
            return null;
        });
        f.engine.releasePrepare("A");
        f.tasks.runUntilIdle();
        assertTrue(future.isDone());
        assertEquals(List.of(), copies());
    }
}
