package kr.hirest.plugman.paper.link;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.platform.Link;
import kr.hirest.plugman.core.platform.LinkReport;
import kr.hirest.plugman.core.platform.Tasks;
import kr.hirest.plugman.paper.inspect.Jars;
import kr.hirest.plugman.paper.link.LinkKit.Pool;
import kr.hirest.plugman.paper.link.LinkKit.Probe;
import kr.hirest.plugman.paper.link.LinkKit.ProbeClasses;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The L5 review findings that concern the class index and the linkage. */
class LinkReviewTest {
    private static final PluginId TARGET = new PluginId("Target");

    private final Map<PluginId, ClassLoader> loaders = new HashMap<>();
    private final Map<PluginId, List<ClassLoader>> extras = new HashMap<>();
    private final ProbeClasses classes = new ProbeClasses();
    private final ClassIndex index = new ClassIndex();
    private final LoaderLookup lookup = new LoaderLookup() {
        @Override
        public Optional<ClassLoader> loader(PluginId id) {
            return Optional.ofNullable(loaders.get(id));
        }

        @Override
        public Collection<ClassLoader> extra(PluginId id) {
            return extras.getOrDefault(id, List.of());
        }
    };
    private Pool pool;
    private Probe target;
    private Path targetJar;
    private Path libraryJar;
    private Probe library;

    @TempDir
    Path dir;

    @BeforeEach
    void world() throws IOException {
        pool = new Pool(4);
        libraryJar = Jars.jar(dir.resolve("lib.jar"), Map.of("lib/Util.class", LinkKit.plain("lib.Util")));
        var entries = new LinkedHashMap<String, byte[]>();
        for (var name : List.of("t.Target", "t.Other")) entries.put(Jars.entry(name), LinkKit.plain(name));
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

    private Probe plugin(String name, ClassLoader parent, String... resolves) throws Exception {
        var jar = Jars.jar(dir.resolve(name + ".jar"), Map.of("p/" + name + ".class", LinkKit.plain("p." + name)));
        var loader = new Probe(jar, parent);
        for (var resolved : resolves) LinkKit.resolve(resolved, loader);
        loaders.put(new PluginId(name), loader);
        return loader;
    }

    private List<PluginInfo> infos(String... names) {
        var list = new ArrayList<PluginInfo>();
        for (var name : names) list.add(LinkKit.info(name));
        return list;
    }

    private LinkReport scan(LoadedLinkage linkage, String... candidates) throws Exception {
        return linkage.users(LinkKit.info("Target"), targetJar, infos(candidates)).get(60, TimeUnit.SECONDS);
    }

    private LoadedLinkage linkage() {
        return new LoadedLinkage(lookup, classes, index, pool);
    }

    // ---- 2, 3, 5, 6: the class index ----

    @Test
    void aSlowCaptureOfAnOlderVersionCannotOverwriteTheNewerOne() throws IOException {
        var v1 = Jars.jar(dir.resolve("v1.jar"), Map.of("a/Old.class", new byte[] {1}));
        var v2 = Jars.jar(dir.resolve("v2.jar"), Map.of("a/New.class", new byte[] {1}));
        var id = new PluginId("P");
        var slow = index.begin(id);
        index.drop(id);
        var fast = index.begin(id);
        assertEquals(ClassIndex.Outcome.COMPLETE, index.capture(fast, List.of(NameSource.of(v2))));
        assertEquals(ClassIndex.Outcome.STALE, index.capture(slow, List.of(NameSource.of(v1))));
        assertEquals(List.of("a.New"), list(index.names(id).orElseThrow()));
    }

    @Test
    void aCaptureThatEndsAfterTheDropLeavesNoEntry() throws IOException {
        var id = new PluginId("P");
        var token = index.begin(id);
        index.drop(id);
        assertEquals(ClassIndex.Outcome.STALE, index.capture(token, List.of(NameSource.of(targetJar))));
        assertTrue(index.names(id).isEmpty());
        assertTrue(index.pending(id).isDone());
    }

    @Test
    void namesComeFromTheOpenJarAndAChangedOrClosedSourceOnlyFlagsTheEntry() throws IOException {
        var other = Jars.jar(dir.resolve("other.jar"), Map.of("o/Other.class", new byte[] {1}));
        var id = new PluginId("P");
        try (var open = new JarFile(targetJar.toFile())) {
            assertEquals(ClassIndex.Outcome.COMPLETE, index.capture(index.begin(id), List.of(NameSource.of(open))));
            assertEquals(List.of("t.Other", "t.Target"), list(index.names(id).orElseThrow()));
            var size = java.nio.file.Files.size(other);
            var modified = java.nio.file.Files.getLastModifiedTime(other).toMillis();
            assertEquals(ClassIndex.Outcome.COMPLETE, index.capture(index.begin(id), List.of(NameSource.of(open), NameSource.of(other, size, modified))));
            assertEquals(ClassIndex.Outcome.INCOMPLETE, index.capture(index.begin(id), List.of(NameSource.of(open), NameSource.of(other, size + 1, modified))),
                "the file is not the one that was loaded");
            assertEquals(List.of("t.Other", "t.Target"), list(index.names(id).orElseThrow()), "the names of the other sources stay");
            assertFalse(index.complete(id));
        }
        var closed = new JarFile(targetJar.toFile());
        closed.close();
        assertEquals(ClassIndex.Outcome.INCOMPLETE, index.capture(index.begin(id), List.of(NameSource.of(closed))));
    }

    @Test
    void anIncompleteIndexStillFindsTheUsersItKnowsAndAddsARiskLine() throws Exception {
        plugin("User", target, "t.Target");
        var token = index.begin(TARGET);
        index.capture(token, List.of(NameSource.of(targetJar), NameSource.of(dir.resolve("gone.jar"))));
        var report = scan(linkage(), "User");
        assertEquals(Map.of(new PluginId("User"), new Link("t.Target", true)), report.users());
        assertEquals(1, report.risks().size());
        assertTrue(java.util.Set.of("risk.class-loader-list", "risk.linkage-unknown").contains(report.risks().get(0).key().path()));
    }

    @Test
    void aScanWaitsForTheCaptureThatIsRunningAndGivesUpAfterTheLimit() throws Exception {
        plugin("User", target, "t.Target");
        index.drop(TARGET);
        var token = index.begin(TARGET);
        var future = linkage().users(LinkKit.info("Target"), targetJar, infos("User"));
        Thread.sleep(150);
        assertFalse(future.isDone(), "the class names are not there yet");
        index.capture(token, List.of(NameSource.of(targetJar)));
        assertEquals(Map.of(new PluginId("User"), new Link("t.Target", true)), future.get(60, TimeUnit.SECONDS).users());

        index.drop(TARGET);
        index.begin(TARGET);
        var started = System.nanoTime();
        var giveUp = new LoadedLinkage(lookup, classes, index, pool, Duration.ofMillis(200)).users(LinkKit.info("Target"), targetJar, infos("User"));
        var report = giveUp.get(60, TimeUnit.SECONDS);
        assertTrue((System.nanoTime() - started) >= 150_000_000L, "it waited");
        assertEquals(Map.of(), report.users());
        assertEquals(1, report.risks().size());
    }

    // ---- N3, N5: permits, futures and the capture that takes over ----

    @Test
    void aFutureThatIsCancelledByItsConsumerWhileTheCaptureIsPendingLeaksNoPermit() throws Exception {
        plugin("User", target, "t.Target");
        index.drop(TARGET);
        var token = index.begin(TARGET);
        var linkage = linkage();
        var asked = linkage.users(LinkKit.info("Target"), targetJar, infos("User"));
        asked.cancel(true);
        index.capture(token, List.of(NameSource.of(targetJar)));
        assertNoScan(linkage, "the permit of a scan that nobody waits for is given back");
        assertEquals(Map.of(new PluginId("User"), new Link("t.Target", true)), scan(linkage, "User").users());
        assertNoScan(linkage, "the scan is over");
    }

    /** A permit is given back after the future is completed, on the thread of the scan. */
    private static void assertNoScan(LoadedLinkage linkage, String what) throws InterruptedException {
        var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (linkage.activeScans() != 0 && System.nanoTime() < end) Thread.sleep(10);
        assertEquals(0, linkage.activeScans(), what);
    }

    @Test
    void aScanKeepsWaitingWhenANewerCaptureTakesOver() throws Exception {
        plugin("User", target, "t.Target");
        index.drop(TARGET);
        var first = index.begin(TARGET);
        var future = linkage().users(LinkKit.info("Target"), targetJar, infos("User"));
        Thread.sleep(100);
        var second = index.begin(TARGET);
        Thread.sleep(200);
        assertFalse(future.isDone(), "the capture that was waited for was replaced, the newer one is still running");
        assertEquals(ClassIndex.Outcome.STALE, index.capture(first, List.of(NameSource.of(targetJar))));
        assertFalse(future.isDone());
        index.capture(second, List.of(NameSource.of(targetJar)));
        assertEquals(Map.of(new PluginId("User"), new Link("t.Target", true)), future.get(60, TimeUnit.SECONDS).users());
    }

    @Test
    void aBeginRemovesTheOldNamesSoNobodyTakesThemForTheNewVersion() {
        assertTrue(index.complete(TARGET));
        index.begin(TARGET);
        assertTrue(index.names(TARGET).isEmpty());
        assertFalse(index.complete(TARGET));
    }

    @Test
    void aCaptureThatDiesWithAnErrorStillEndsThePending() {
        var id = new PluginId("P");
        var token = index.begin(id);
        assertThrows(StackOverflowError.class, () -> index.capture(token, List.of(sink -> {
            throw new StackOverflowError();
        })));
        assertTrue(index.pending(id).isDone());
    }

    @Test
    void theWaitersOfACaptureAreWokenOutsideTheMapLock() {
        var id = new PluginId("P");
        index.begin(id);
        index.pending(id).thenRun(() -> index.begin(id));
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(60), () -> index.drop(id));
        assertFalse(index.pending(id).isDone(), "the waiter began a new capture, which the drop must not remove");
    }

    @Test
    void theAdapterSamplesEveryKindOfLoaderThatIsLoaded() throws Exception {
        var internals = kr.hirest.plugman.paper.check.Internals.resolve().classLoaders();
        var host = plugin("Host", target);
        var addonJar = Jars.jar(dir.resolve("addon2.jar"), Map.of("x/Addon.class", LinkKit.plain("x.Addon")));
        try (var addon = new Addon(addonJar, host); var plain = new java.net.URLClassLoader(new java.net.URL[0], null)) {
            var kinds = List.<Class<?>>of(Probe.class, Addon.class, java.net.URLClassLoader.class);
            assertTrue(new ServerLoadedClasses(internals, () -> List.of(target, addon), kinds).available());
            assertFalse(new ServerLoadedClasses(internals, () -> List.of(target, addon, plain), kinds).available(),
                "one kind that cannot be asked makes the answer no, however many other loaders can");
            assertFalse(new ServerLoadedClasses(internals, List::of, kinds).available());
        }
    }

    // ---- 4: loaders below a candidate ----

    @Test
    void aChildLoaderOfACandidateIsOnlyFoundWhenTheEngineNamesIt() throws Exception {
        var host = plugin("Host", target);
        var addonJar = Jars.jar(dir.resolve("addon.jar"), Map.of("x/Addon.class", LinkKit.plain("x.Addon")));
        try (var addon = new Probe(addonJar, host)) {
            LinkKit.resolve("t.Target", addon);
            assertEquals(Map.of(), scan(linkage(), "Host").users(), "documented blind spot: the child records it, not the parent");
            extras.put(new PluginId("Host"), List.of(addon, addon));
            assertEquals(Map.of(new PluginId("Host"), new Link("t.Target", true)), scan(linkage(), "Host").users());
        }
    }

    @Test
    void aLibraryLoaderIsAskedOnlyWhenItsParentChainReachesAPluginLoader() throws Exception {
        var user = plugin("User", target);
        var made = new Probe(libraryJar, ClassLoader.getPlatformClassLoader());
        var below = new Probe(libraryJar, user);
        var asked = Collections.newSetFromMap(new IdentityHashMap<ClassLoader, Boolean>());
        var spying = new ProbeClasses() {
            @Override
            public Class<?> find(ClassLoader loader, String name) {
                asked.add(loader);
                return super.find(loader, name);
            }
        };
        spying.libraries.putAll(classes.libraries);
        spying.libraries.put(user, made);
        var linkage = new LoadedLinkage(lookup, spying, index, pool);
        scan(linkage, "User");
        assertTrue(asked.contains(user));
        assertFalse(asked.contains(made), "a loader that the server made cannot have resolved a plugin class");
        asked.clear();
        spying.libraries.put(user, below);
        scan(linkage, "User");
        assertTrue(asked.contains(below));
        made.close();
        below.close();
    }

    // ---- 19: cost ----

    @Test
    void atMostTwoScansRunAtTheSameTime() throws Exception {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < 5000; i++) entries.put("big/Type" + i + ".class", new byte[] {1});
        var bigJar = Jars.jar(dir.resolve("big.jar"), entries);
        var big = new Probe(bigJar, library);
        loaders.put(new PluginId("Big"), big);
        index.capture(new PluginId("Big"), List.of(bigJar));
        var names = new ArrayList<String>();
        for (var i = 0; i < 30; i++) {
            plugin("P" + i, target);
            names.add("P" + i);
        }
        var linkage = linkage();
        var futures = new ArrayList<CompletableFuture<LinkReport>>();
        for (var i = 0; i < 8; i++) futures.add(linkage.users(LinkKit.info("Big"), bigJar, infos(names.toArray(String[]::new))));
        var most = 0;
        while (futures.stream().anyMatch(future -> !future.isDone())) most = Math.max(most, linkage.activeScans());
        for (var future : futures) assertEquals(Map.of(), future.get(60, TimeUnit.SECONDS).users());
        assertEquals(LoadedLinkage.MAX_SCANS, most, "eight scans were asked for, two ran at the same time");
        assertEquals(0, linkage.activeScans());
        big.close();
    }

    @Test
    void aScanOfSixtyPluginsWithFiveThousandNamesOnRealLoadersIsMeasured() throws Exception {
        var entries = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < 5000; i++) entries.put("big/pkg" + (i % 40) + "/Type" + i + ".class", new byte[] {1});
        var bigJar = Jars.jar(dir.resolve("big.jar"), entries);
        var big = new Probe(bigJar, library);
        loaders.put(new PluginId("Big"), big);
        index.capture(new PluginId("Big"), List.of(bigJar));
        var names = new ArrayList<String>();
        for (var i = 0; i < 60; i++) {
            plugin("P" + i, target);
            names.add("P" + i);
        }
        var linkage = linkage();
        var best = Long.MAX_VALUE;
        for (var round = 0; round < 4; round++) {
            var start = System.nanoTime();
            var report = linkage.users(LinkKit.info("Big"), bigJar, infos(names.toArray(String[]::new))).get(60, TimeUnit.SECONDS);
            if (round > 0) best = Math.min(best, (System.nanoTime() - start) / 1_000_000);
            assertEquals(Map.of(), report.users());
        }
        System.out.println("linkage on real loaders, 60 plugins x 5000 names, no user found: best of 3 = " + best + " ms");
        assertTrue(best < 10_000, "best of 3 was " + best + " ms");
        big.close();
    }

    @Test
    void theFirstClassFoundIsTheEvidenceAndEndsThatCandidate() throws Exception {
        plugin("Late", target, "t.Target");
        plugin("Early", target, "t.Other", "t.Target");
        var report = scan(linkage(), "Late", "Early");
        assertEquals(new Link("t.Target", true), report.users().get(new PluginId("Late")));
        assertEquals(new Link("t.Other", true), report.users().get(new PluginId("Early")));
    }

    // ---- 21: shutdown ----

    @Test
    void closeCompletesScansThatCanNeverFinishAndRefusesNewOnes() throws Exception {
        plugin("User", target, "t.Target");
        var parked = new ArrayList<Runnable>();
        Tasks never = new Pool() {
            @Override
            public void async(Runnable r) {
                parked.add(r);
            }
        };
        var linkage = new LoadedLinkage(lookup, classes, index, never);
        var queued = new ArrayList<CompletableFuture<LinkReport>>();
        for (var i = 0; i < 4; i++) queued.add(linkage.users(LinkKit.info("Target"), targetJar, infos("User")));
        assertFalse(queued.get(0).isDone());
        linkage.close();
        for (var future : queued) assertCancelled(future);
        assertCancelled(linkage.users(LinkKit.info("Target"), targetJar, infos("User")));
        parked.forEach(Runnable::run);
        ((Pool) never).close();
    }

    @Test
    void theServerAdapterSaysNoForLoadersItCannotAskAndWhenNothingIsLoaded() {
        var adapter = new ServerLoadedClasses(kr.hirest.plugman.paper.check.Internals.resolve().classLoaders(), List::of);
        assertFalse(adapter.available());
        assertEquals(null, adapter.find(target, "t.Target"));
        assertEquals(null, adapter.libraries(target));
        assertFalse(new ServerLoadedClasses(kr.hirest.plugman.paper.check.Internals.resolve().classLoaders(), () -> List.of(target)).available());
    }

    /** A loader class of its own, as an addon or expansion host makes one. */
    public static final class Addon extends java.net.URLClassLoader {
        public Addon(Path jar, ClassLoader parent) throws IOException {
            super(new java.net.URL[] {jar.toUri().toURL()}, parent);
        }
    }

    @Test
    void anAddonLoaderThatIsNoPluginLoaderIsAskedThroughItsOwnClass() throws Exception {
        var host = plugin("Host", target);
        var addonJar = Jars.jar(dir.resolve("addon.jar"), Map.of("x/Addon.class", LinkKit.plain("x.Addon")));
        var adapter = new ServerLoadedClasses(kr.hirest.plugman.paper.check.Internals.resolve().classLoaders(), List::of);
        try (var addon = new Addon(addonJar, host); var plain = new java.net.URLClassLoader(new java.net.URL[0], null)) {
            var resolved = LinkKit.resolve("t.Target", addon);
            assertEquals(resolved, adapter.find(addon, "t.Target"));
            assertEquals(null, adapter.find(addon, "t.Never"));
            assertEquals(null, adapter.find(plain, "t.Target"), "a plain URLClassLoader stays blind: java.base is closed");
        }
    }

    private static List<java.lang.ref.WeakReference<?>> askAndForget(ServerLoadedClasses adapter) throws Exception {
        var definer = new LinkKit.Definer();
        var type = definer.define("x.Dyn", LinkKit.urlLoaderClass("x.Dyn"));
        var dyn = (ClassLoader) type.getDeclaredConstructor().newInstance();
        assertEquals(null, adapter.find(dyn, "java.lang.String"));
        return List.of(new java.lang.ref.WeakReference<>(definer), new java.lang.ref.WeakReference<>(dyn));
    }

    @Test
    void askingALoaderPinsNeitherItNorTheLoaderThatDefinedItsClass() throws Exception {
        var adapter = new ServerLoadedClasses(kr.hirest.plugman.paper.check.Internals.resolve().classLoaders(), List::of);
        var weak = askAndForget(adapter);
        assertTrue(GcSupport.awaitCleared(Duration.ofSeconds(30), weak), "the handle of a loader class must not keep that class or its loader alive");
    }

    /** A future that was cancelled reports it directly or as the cause of an ExecutionException, depending on how it was copied. */
    private static void assertCancelled(CompletableFuture<LinkReport> future) {
        var thrown = assertThrows(Exception.class, () -> future.get(60, TimeUnit.SECONDS));
        assertTrue(thrown instanceof CancellationException || thrown.getCause() instanceof CancellationException, thrown.toString());
    }

    @Test
    void aScanWhoseFutureEndedWhileItsCaptureWasPendingTakesNoPermitWhenTheCaptureEnds() throws Exception {
        index.drop(TARGET);
        var token = index.begin(TARGET);
        var linkage = linkage();
        linkage.users(LinkKit.info("Target"), targetJar, infos());
        linkage.close();
        index.capture(token, List.of(NameSource.of(targetJar)));
        Thread.sleep(300);
        assertEquals(0, linkage.activeScans());
    }

    private static List<String> list(Iterable<String> names) {
        var all = new ArrayList<String>();
        names.forEach(all::add);
        return all;
    }
}
