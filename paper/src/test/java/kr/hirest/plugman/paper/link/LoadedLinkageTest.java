package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.paper.inspect.Jars;
import kr.hirest.plugman.paper.link.LinkKit.OwnFirst;
import kr.hirest.plugman.paper.link.LinkKit.Pool;
import kr.hirest.plugman.paper.link.LinkKit.Probe;
import kr.hirest.plugman.paper.link.LinkKit.ProbeClasses;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real class loader hierarchies: who has resolved a class of the target, and what the scan must never do. */
class LoadedLinkageTest {
    private static final PluginId TARGET = new PluginId("Target");

    private final Map<PluginId, ClassLoader> loaders = new HashMap<>();
    private final ProbeClasses classes = new ProbeClasses();
    private final ClassIndex index = new ClassIndex();
    private final Pool pool = new Pool();
    private final LoadedLinkage linkage = new LoadedLinkage(id -> Optional.ofNullable(loaders.get(id)), classes, index, pool);

    @TempDir
    Path dir;

    private Probe library;
    private Probe target;
    private Path targetJar;
    private Path libraryJar;

    @BeforeEach
    void world() throws IOException {
        libraryJar = Jars.jar(dir.resolve("lib.jar"), Map.of("lib/Util.class", LinkKit.plain("lib.Util")));
        var entries = new LinkedHashMap<String, byte[]>();
        for (var name : List.of("t.Target", "t.Other", "t.Zeta")) entries.put(Jars.entry(name), LinkKit.plain(name));
        entries.put("t/Boom.class", LinkKit.booby("t.Boom"));
        targetJar = Jars.jar(dir.resolve("target.jar"), entries);
        library = new Probe(libraryJar, ClassLoader.getPlatformClassLoader());
        target = new Probe(targetJar, library);
        loaders.put(TARGET, target);
        classes.libraries.put(target, library);
        index.capture(TARGET, ClassIndex.locations(target, library));
    }

    @AfterEach
    void close() throws Exception {
        pool.close();
        target.close();
        library.close();
    }

    private Probe plugin(String name, Probe parent, String... resolves) throws Exception {
        var jar = Jars.jar(dir.resolve(name + ".jar"), Map.of("p/" + name + ".class", LinkKit.plain("p." + name)));
        var loader = new Probe(jar, parent);
        for (var resolved : resolves) LinkKit.resolve(resolved, loader);
        loaders.put(new PluginId(name), loader);
        return loader;
    }

    private LinkReport scan(String... candidates) throws Exception {
        var infos = new ArrayList<kr.hirest.plugman.core.model.PluginInfo>();
        for (var name : candidates) infos.add(LinkKit.info(name));
        return linkage.users(LinkKit.info("Target"), targetJar, infos).get(60, TimeUnit.SECONDS);
    }

    @Test
    void aPluginThatResolvedClassesOfTheTargetIsLinkedWithTheFirstSortedNameAndTheCount() throws Exception {
        plugin("User", target, "t.Zeta", "t.Other", "t.Target");
        plugin("Single", target, "t.Zeta");
        plugin("Bystander", target);
        var report = scan("User", "Single", "Bystander");
        assertEquals(Map.of(new PluginId("User"), new Link("t.Other", true), new PluginId("Single"), new Link("t.Zeta", true)),
            report.users());
        assertEquals(List.of(), report.risks());
        assertEquals(List.of(new PluginId("User"), new PluginId("Single")), List.copyOf(report.users().keySet()));
    }

    @Test
    void aLibraryClassOfTheTargetCounts() throws Exception {
        plugin("UsesLib", target, "lib.Util");
        var report = scan("UsesLib");
        assertEquals(Map.of(new PluginId("UsesLib"), new Link("lib.Util", true)), report.users());
    }

    @Test
    void aClassThatTheCandidateResolvedThroughItsOwnLibraryLoaderIsFoundToo() throws Exception {
        var ownLibrary = new Probe(Jars.jar(dir.resolve("own.jar"), Map.of("own/Marker.class", LinkKit.plain("own.Marker"))), target);
        var holder = plugin("Holder", null);
        classes.libraries.put(holder, ownLibrary);
        LinkKit.resolve("t.Target", ownLibrary);
        assertEquals(Map.of(new PluginId("Holder"), new Link("t.Target", true)), scan("Holder").users());
        ownLibrary.close();
    }

    @Test
    void aNameThatBothJarsHaveIsNotLinkedWhenTheCandidateUsesItsOwnCopy() throws Exception {
        var shadedJar = Jars.jar(dir.resolve("shaded.jar"), Map.of("t/Target.class", LinkKit.plain("t.Target"),
            "t/Other.class", LinkKit.plain("t.Other")));
        try (var shaded = new OwnFirst(shadedJar, target)) {
            loaders.put(new PluginId("Shaded"), shaded);
            LinkKit.resolve("t.Target", shaded);
            LinkKit.resolve("t.Other", shaded);
            assertEquals(shaded, shaded.loaded("t.Target").getClassLoader(), "control: the copy is defined by the candidate");
            plugin("Mixed", target, "t.Zeta");
            assertEquals(Map.of(new PluginId("Mixed"), new Link("t.Zeta", true)), scan("Shaded", "Mixed").users());
        }
    }

    @Test
    void theTargetItselfAndAPluginOnTheSameLoaderAreNeverItsUsers() throws Exception {
        loaders.put(new PluginId("Twin"), target);
        plugin("Real", target, "t.Target");
        var report = scan("Target", "Twin", "Real");
        assertEquals(List.of(new PluginId("Real")), List.copyOf(report.users().keySet()));
    }

    @Test
    void aGoneLoaderGivesNoUsersAndNoError() throws Exception {
        plugin("User", target, "t.Target");
        assertEquals(List.of(new PluginId("User")), List.copyOf(scan("Gone", "User", "NeverLoaded").users().keySet()));
        loaders.remove(TARGET);
        var none = scan("User");
        assertEquals(Map.of(), none.users());
        assertEquals(List.of(), none.risks());
    }

    @Test
    void withoutTheInternalsOrWithoutACompleteIndexThereAreNoUsersAndOneRisk() throws Exception {
        plugin("User", target, "t.Target");
        classes.available = false;
        var unavailable = scan("User");
        assertEquals(Map.of(), unavailable.users());
        assertEquals(1, unavailable.risks().size());
        assertTrue(java.util.Set.of("risk.class-loader-list", "risk.linkage-unknown").contains(unavailable.risks().get(0).key().path()));
        assertTrue(unavailable.risks().get(0).args().toString().contains("findLoadedClass"));
        classes.available = true;
        assertEquals(1, scan("User").users().size(), "control");
        index.capture(TARGET, List.of(dir.resolve("gone.jar")));
        var incomplete = scan("User");
        assertEquals(Map.of(), incomplete.users());
        assertEquals(1, incomplete.risks().size());
        index.drop(TARGET);
        assertEquals(Map.of(), scan("User").users());
        assertEquals(1, scan("User").risks().size());
    }

    @Test
    void noClassIsEverInitialised() throws Exception {
        plugin("User", target, "t.Boom");
        var report = scan("User");
        assertEquals(Map.of(new PluginId("User"), new Link("t.Boom", true)), report.users());
        assertEquals(LinkKit.resolve("t.Boom", target), target.loaded("t.Boom"));
        var first = assertThrows(ExceptionInInitializerError.class, () -> Class.forName("t.Boom", true, target),
            "the first initialisation is the first attempt: the scan did not try before");
        assertInstanceOf(IllegalStateException.class, first.getCause());
    }

    @Test
    void aFailingTaskQueueOrLookupFailsTheFutureInsteadOfHanging() throws Exception {
        var shutDown = new Pool() {
            @Override
            public void async(Runnable r) {
                throw new IllegalStateException("scheduler is shut down");
            }
        };
        var refusing = new LoadedLinkage(id -> Optional.of(target), classes, index, shutDown);
        var failed = refusing.users(LinkKit.info("Target"), targetJar, List.of());
        shutDown.close();
        assertInstanceOf(IllegalStateException.class, assertThrows(ExecutionException.class, () -> failed.get(60, TimeUnit.SECONDS)).getCause());
        plugin("User", target, "t.Target");
        var broken = new LoadedLinkage(id -> Optional.ofNullable(loaders.get(id)), new ProbeClasses() {
            @Override
            public Class<?> find(ClassLoader loader, String name) {
                throw new IllegalArgumentException("boom");
            }
        }, index, pool);
        var future = broken.users(LinkKit.info("Target"), targetJar, List.of(LinkKit.info("User")));
        assertInstanceOf(IllegalArgumentException.class, assertThrows(ExecutionException.class, () -> future.get(60, TimeUnit.SECONDS)).getCause());
    }

    @Test
    void sixtyPluginsWithFiveThousandNamesEachAreScannedInUnderThreeHundredMilliseconds() throws Exception {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < 5000; i++) entries.put("big/pkg" + (i % 40) + "/Type" + i + ".class", new byte[] {1});
        var bigJar = Jars.jar(dir.resolve("big.jar"), entries);
        var big = new PluginId("Big");
        index.capture(big, List.of(bigJar));
        var names = new ArrayList<String>();
        index.names(big).orElseThrow().forEach(names::add);
        var targetClass = LinkKit.resolve("t.Target", target);
        var fakeLoaders = new HashMap<PluginId, ClassLoader>();
        var resolved = new HashMap<ClassLoader, java.util.Set<String>>();
        var candidates = new ArrayList<kr.hirest.plugman.core.model.PluginInfo>();
        for (var i = 0; i < 60; i++) {
            var loader = new ClassLoader() {
            };
            fakeLoaders.put(new PluginId("P" + i), loader);
            candidates.add(LinkKit.info("P" + i));
            resolved.put(loader, new java.util.HashSet<>(names.subList(i * 7, i * 7 + 10)));
        }
        fakeLoaders.put(big, new ClassLoader() {
        });
        var fake = new LoadedClasses() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public Class<?> find(ClassLoader loader, String name) {
                var set = resolved.get(loader);
                return set != null && set.contains(name) ? targetClass : null;
            }

            @Override
            public ClassLoader libraries(ClassLoader pluginLoader) {
                return null;
            }
        };
        // the fake answers with a class that the target's loader defined, so every resolved name is a use of the target
        fakeLoaders.put(big, target);
        var bigLinkage = new LoadedLinkage(id -> Optional.ofNullable(fakeLoaders.get(id)), fake, index, pool);
        var best = Long.MAX_VALUE;
        LinkReport report = null;
        for (var round = 0; round < 4; round++) {
            var start = System.nanoTime();
            report = bigLinkage.users(LinkKit.info("Big"), bigJar, candidates).get(60, TimeUnit.SECONDS);
            if (round > 0) best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
        }
        System.out.println("linkage 60 plugins x 5000 names: best of 3 = " + best + " ms, async tasks over 4 scans = " + pool.asyncTasks.get());
        assertEquals(60, report.users().size());
        for (var i = 0; i < 60; i++) {
            assertEquals(new Link(names.get(i * 7), true), report.users().get(new PluginId("P" + i)));
        }
        assertTrue(best < 300, "best of 3 was " + best + " ms");
    }

    @Test
    void theCallReturnsAtOnceAndTheFutureCompletesOnTheTaskThread() throws Exception {
        plugin("User", target, "t.Target");
        var future = linkage.users(LinkKit.info("Target"), targetJar, List.of(LinkKit.info("User")));
        assertEquals(1, future.get(60, TimeUnit.SECONDS).users().size());
        assertTrue(pool.asyncTasks.get() >= 1);
    }
}
