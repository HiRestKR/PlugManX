package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Support;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static kr.hirest.plugman.paper.inspect.Jars.Cls;
import static kr.hirest.plugman.paper.inspect.Jars.Kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The operation rules (K24, K25), the live seam, broken and huge inputs, multi-release jars and the speed target. */
class InspectorOpsTest {
    private static final PluginId ID = new PluginId("P");
    private static final FeatureFinding WORLD = new FeatureFinding(ID, Feature.WORLD_GENERATOR, Support.FORCE_ONLY, "world, world_nether");

    private final List<String> debug = new ArrayList<>();
    private final AtomicInteger asked = new AtomicInteger();
    private final PaperJarInspector inspector = new PaperJarInspector(running -> {
        asked.incrementAndGet();
        return List.of(WORLD);
    }, (registry, key) -> true, Jars.API, debug::add);

    @TempDir
    Path dir;

    private static PluginInfo running(Path jar) {
        return new PluginInfo(ID, "1.0", PluginKind.PAPER, PluginState.ENABLED, false, List.of(), "", jar, Set.of(), Set.of(), Set.of(), Set.of(),
            List.of());
    }

    private Path pluginJar() throws IOException {
        return Jars.jar(dir.resolve("p.jar"), Jars.with(Jars.plugin("P", "a.Main", ""),
            Cls.of("a.Main").call("java.lang.Thread", "start", "()V", Kind.VIRTUAL)));
    }

    @Test
    void unloadAndDisableOfARunningPluginAnswerWithLiveFindingsOnlyAndNeverOpenTheJar() throws IOException {
        var gone = dir.resolve("gone.jar");
        for (var op : List.of(Op.UNLOAD, Op.DISABLE)) {
            assertEquals(List.of(WORLD), inspector.inspect(gone, op, Optional.of(running(gone))), op.name());
        }
        var damaged = dir.resolve("damaged.jar");
        java.nio.file.Files.writeString(damaged, "no zip");
        assertEquals(List.of(WORLD), inspector.inspect(damaged, Op.UNLOAD, Optional.of(running(damaged))));
        assertEquals(3, asked.get());
        var jar = pluginJar();
        assertEquals(List.of(WORLD), inspector.inspect(jar, Op.UNLOAD, Optional.of(running(jar))), "no static finding for an unload");
    }

    @Test
    void reloadAndRestartAddTheLiveFindingsToTheStaticOnes() throws IOException {
        var jar = pluginJar();
        for (var op : List.of(Op.RELOAD, Op.RESTART)) {
            var found = inspector.inspect(jar, op, Optional.of(running(jar)));
            assertEquals(List.of(Feature.OWN_THREADS, Feature.WORLD_GENERATOR), found.stream().map(FeatureFinding::feature).toList(), op.name());
            assertEquals(WORLD, found.get(1));
        }
        assertThrows(IOException.class, () -> inspector.inspect(dir.resolve("gone.jar"), Op.RELOAD, Optional.of(running(jar))));
    }

    @Test
    void loadEnableAndAnOperationWithoutARunningPluginAskNothingLive() throws IOException {
        var jar = pluginJar();
        assertEquals(List.of(Feature.OWN_THREADS), inspector.inspect(jar, Op.LOAD, Optional.empty()).stream().map(FeatureFinding::feature).toList());
        assertEquals(1, inspector.inspect(jar, Op.ENABLE, Optional.of(running(jar))).size());
        assertEquals(1, inspector.inspect(jar, Op.RELOAD, Optional.empty()).size());
        assertEquals(0, asked.get());
    }

    @Test
    void aClassThatCannotBeParsedIsSkippedAndLoggedOnce() throws IOException {
        var entries = Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main").call("java.lang.Thread", "start", "()V", Kind.VIRTUAL));
        var truncated = Cls.of("a.Cut").bytes();
        entries.put("a/Cut.class", java.util.Arrays.copyOf(truncated, truncated.length - 20));
        entries.put("a/Junk.class", Jars.text("junk"));
        entries.put("a/Bad.class", java.util.Arrays.copyOf(truncated, 12));
        var found = inspector.inspect(Jars.jar(dir.resolve("p.jar"), entries), Op.LOAD, Optional.empty());
        assertEquals(List.of(Feature.OWN_THREADS), found.stream().map(FeatureFinding::feature).toList());
        assertEquals(1, debug.size());
        assertTrue(debug.get(0).startsWith("3 class file(s) of p.jar cannot be parsed"), debug.get(0));
    }

    @Test
    void aClassOfAVersionThisJdkCannotReadIsNotAnError() throws IOException {
        var entries = Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main").version(ClassFile.latestMajorVersion() + 1));
        var jar = Jars.jar(dir.resolve("p.jar"), entries);
        assertEquals(List.of(), inspector.inspect(jar, Op.LOAD, Optional.empty()));
        assertEquals(ClassFile.latestMajorVersion() + 1, inspector.descriptor(jar).classVersion());
        assertEquals(List.of(), debug);
    }

    @Test
    void tooManyClassesIsAnIoException() throws IOException {
        var entries = new LinkedHashMap<>(Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main")));
        for (var i = 0; i <= JarScan.MAX_CLASSES; i++) entries.put("c/C" + i + ".class", new byte[] {1});
        var jar = Jars.jar(dir.resolve("big.jar"), entries);
        var e = assertThrows(IOException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty()));
        assertTrue(e.getMessage().startsWith("jar is too large to inspect"), e.getMessage());
    }

    @Test
    void aMultiReleaseJarIsReadAsThisJavaVersionWouldReadIt() throws IOException {
        var entries = Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main"));
        entries.put("META-INF/MANIFEST.MF", Jars.text("Manifest-Version: 1.0\nMulti-Release: true\n\n"));
        entries.put("META-INF/versions/21/a/Main.class", Cls.of("a.Main").call("java.lang.Thread", "start", "()V", Kind.VIRTUAL).bytes());
        entries.put("META-INF/versions/99/a/Main.class", Cls.of("a.Main").call("java.lang.System", "load", "(Ljava/lang/String;)V", Kind.STATIC)
            .version(99).bytes());
        entries.put("META-INF/versions/21/module-info.class", Cls.of("module-info").call("java.lang.System", "load", "(Ljava/lang/String;)V", Kind.STATIC).bytes());
        var found = inspector.inspect(Jars.jar(dir.resolve("p.jar"), entries), Op.LOAD, Optional.empty());
        assertEquals(List.of(Feature.OWN_THREADS), found.stream().map(FeatureFinding::feature).toList());
    }

    @Test
    void threeThousandClassesAreInspectedInUnderFourHundredMilliseconds() throws IOException {
        var entries = new LinkedHashMap<>(Jars.plugin("P", "a.Main", ""));
        entries.put("a/Main.class", Cls.of("a.Main").construct("g.C0").bytes());
        for (var i = 0; i < 3000; i++) {
            var cls = Cls.of("g.C" + i);
            for (var k = 1; k <= 12; k++) cls.call("g.C" + (i + k * 7) % 3000, "run").string("text" + k);
            cls.call("org.bukkit.Bukkit", "getPluginManager", "()Lorg/bukkit/plugin/PluginManager;", Kind.STATIC)
                .call("java.util.List", "of", "()Ljava/util/List;", Kind.STATIC);
            entries.put("g/C" + i + ".class", cls.bytes());
        }
        var jar = Jars.jar(dir.resolve("big.jar"), entries);
        var best = Long.MAX_VALUE;
        for (var round = 0; round < 4; round++) {
            var start = System.nanoTime();
            inspector.inspect(jar, Op.LOAD, Optional.empty());
            if (round > 0) best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        System.out.println("inspect 3000 classes: best of 3 = " + best + " ms");
        assertTrue(best < 400, "best of 3 was " + best + " ms");
        assertFalse(debug.stream().anyMatch(line -> line.contains("cannot be parsed")), debug.toString());
    }
}
