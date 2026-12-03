package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.entrypoint.Entrypoint;
import io.papermc.paper.plugin.entrypoint.LaunchEntryPointHandler;
import io.papermc.paper.plugin.entrypoint.classloader.group.PaperPluginClassLoaderStorage;
import io.papermc.paper.plugin.provider.classloader.PaperClassLoaderStorage;
import io.papermc.paper.plugin.provider.type.PluginFileType;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.platform.EngineException;
import kr.hirest.plugman.core.platform.Left;
import kr.hirest.plugman.paper.check.Internals;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** On the server's own file types, providers, loaders and groups, with real jars; only libraries are never downloaded. */
class JarPreparerTest {
    @TempDir
    static Path work;

    private static Object oldManager;
    private static final PaperPluginClassLoaderStorage STORAGE = (PaperPluginClassLoaderStorage) PaperClassLoaderStorage.instance();

    private final List<String> resolved = new ArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ProviderBuilder builder = ProviderBuilder.live(Internals.resolve().classLoaders()::loaderOf);
    private final JarPreparer preparer = new JarPreparer(builder, new Prewarm(description -> {
        resolved.addAll(description.getLibraries());
        if (resolved.contains("gone:gone:1")) throw new IllegalStateException("cannot resolve");
        return new URLClassLoader(new URL[0]) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
    }), EngineProblem::english);
    private List<Object> groups;
    private List<Object> global;

    @BeforeAll
    static void folder() throws Exception {
        oldManager = TestJars.pluginFolder(TestJars.manager(work));
    }

    @AfterAll
    static void restore() throws Exception {
        TestJars.pluginFolder(oldManager);
    }

    @BeforeEach
    void before() {
        System.clearProperty(TestJars.LOADER_RAN);
        groups = List.copyOf(STORAGE.getGroups());
        global = List.copyOf(STORAGE.getGlobalGroup().getClassLoaders());
    }

    @AfterEach
    void nothingIsLeftInAnyServerList() {
        assertEquals(groups, STORAGE.getGroups());
        assertEquals(global, STORAGE.getGlobalGroup().getClassLoaders());
        assertTrue(!LaunchEntryPointHandler.INSTANCE.get(Entrypoint.PLUGIN).getRegisteredProviders().iterator().hasNext());
        assertTrue(!LaunchEntryPointHandler.INSTANCE.get(Entrypoint.BOOTSTRAPPER).getRegisteredProviders().iterator().hasNext());
    }

    @Test
    void aPluginYmlJarGivesProviderDescriptorAndResolvedLibraries() throws Exception {
        var jar = TestJars.jar(work, "yml.jar", "plugin.yml", TestJars.spigot("Yml", "depend: [Need]", "softdepend: [Soft]",
            "loadbefore: [Later]", "provides: [Alias]", "libraries: ['a:b:1']"));
        var prepared = (PaperPreparedJar) preparer.prepare(jar);
        var d = prepared.descriptor();
        assertEquals(new PluginId("Yml"), d.id());
        assertEquals("1.0", d.version());
        assertEquals(PluginKind.BUKKIT, d.kind());
        assertEquals(Set.of(new PluginId("Need")), d.required());
        assertEquals(Set.of(new PluginId("Soft")), d.optional());
        assertEquals(Set.of(new PluginId("Later")), d.loadBefore());
        assertEquals(Set.of("Alias"), d.provides());
        assertEquals("tp.Main", d.mainClass());
        assertEquals(69, d.classVersion());
        assertEquals(List.of("a:b:1"), resolved);
        assertTrue(closed.get(), "the loader of the prewarm is closed at once");
        var contents = prepared.take();
        assertNull(contents.providers().loader(), "its loader is made with the instance");
        assertEquals(List.of(), contents.close(builder));
        assertThrows(IllegalStateException.class, contents.file()::entries);
        Files.delete(jar);
    }

    @Test
    void aPluginYmlLoaderRunsDuringPrepare() throws Exception {
        var jar = TestJars.jar(work, "ymlloader.jar", "plugin.yml", TestJars.spigot("YmlLoader", "paper-plugin-loader: tp.Good"));
        preparer.discard(preparer.prepare(jar));
        assertEquals(Thread.currentThread().getName(), System.getProperty(TestJars.LOADER_RAN));
        Files.delete(jar);
    }

    @Test
    void aPaperJarGivesBothProvidersAndALoaderThatHoldsNoPluginClassAndNoGroup() throws Exception {
        var jar = TestJars.jar(work, "paper.jar", "paper-plugin.yml", TestJars.paper("Pap", "bootstrapper: tp.Boot", "loader: tp.Good",
            "dependencies:", "  server:", "    Need: {required: true}", "    Soft: {required: false, load: BEFORE}",
            "    Later: {required: false, load: AFTER, join-classpath: false}", "    Joined: {required: false, load: AFTER}",
            "    Must: {required: true, load: AFTER, join-classpath: false}", "    Seen: {required: false, load: OMIT}", "  bootstrap:", "    Other: {required: true}", "    Maybe: {required: false}"));
        var prepared = (PaperPreparedJar) preparer.prepare(jar);
        assertEquals(PluginKind.PAPER, prepared.descriptor().kind());
        assertEquals(ids("Need", "Must", "Other"), prepared.descriptor().required(), "server and bootstrap");
        assertEquals(ids("Soft", "Joined", "Maybe"), prepared.descriptor().optional());
        assertEquals(ids("Later", "Joined", "Must"), prepared.descriptor().loadBefore());
        assertNotNull(System.getProperty(TestJars.LOADER_RAN));
        var providers = prepared.take().providers();
        assertNotNull(providers.bootstrap());
        var loader = (io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader) providers.loader();
        assertNull(loader.getGroup());
        for (var name : List.of("tp.Main", "tp.Boot", "tp.Good")) assertNull(Internals.resolve().classLoaders().findLoadedClass(loader, name));
        assertEquals(List.of(), builder.close(loader));
        Files.delete(jar);
    }

    @Test
    void anOpenClassLoaderIsOnlyPrewarmedAndBuiltLater() throws Exception {
        var jar = TestJars.jar(work, "open.jar", "paper-plugin.yml", TestJars.paper("Open", "loader: tp.Good", "has-open-classloader: true"));
        var prepared = (PaperPreparedJar) preparer.prepare(jar);
        assertNotNull(System.getProperty(TestJars.LOADER_RAN), "the plugin loader ran");
        var contents = prepared.take();
        assertNull(contents.providers());
        nothingIsLeftInAnyServerList();
        var built = contents.built(builder);
        assertEquals(global.size() + 1, STORAGE.getGlobalGroup().getClassLoaders().size(), "the real loader joins the global group on build");
        assertEquals(built, built.built(builder), "built once");
        assertEquals(List.of(), built.close(builder));
        Files.delete(jar);
    }

    @Test
    void aFailedOpenBuildLeavesTheGroupAsItWas() throws Exception {
        var jar = TestJars.jar(work, "openfail.jar", "paper-plugin.yml", TestJars.paper("OpenFail", "has-open-classloader: true"));
        var broken = new ProviderBuilder(parent -> {
            throw new IllegalStateException("after the loader was registered");
        }, () -> STORAGE.getGlobalGroup().getClassLoaders(), STORAGE::unregisterClassloader);
        var contents = ((PaperPreparedJar) preparer.prepare(jar)).take();
        assertThrows(IllegalStateException.class, () -> contents.built(broken));
        nothingIsLeftInAnyServerList();
        assertEquals(List.of(), contents.close(broken));
        Files.delete(jar);
    }

    @Test
    void theOldAndTheNewJarOfOnePluginArePreparedSideBySide() throws Exception {
        var old = TestJars.jar(work, "old.jar", "plugin.yml", TestJars.spigot("Twice"));
        var fresh = TestJars.jar(work, "new.jar", "plugin.yml", TestJars.spigot("Twice"));
        var a = preparer.prepare(old);
        var b = preparer.prepare(fresh);
        preparer.discard(a);
        preparer.discard(b);
        Files.delete(old);
        Files.delete(fresh);
    }

    @Test
    void aPreparedJarIsUsedExactlyOnce() throws Exception {
        var jar = TestJars.jar(work, "once.jar", "paper-plugin.yml", TestJars.paper("Once"));
        var discarded = preparer.prepare(jar);
        preparer.discard(discarded);
        assertThrows(IllegalStateException.class, () -> preparer.discard(discarded));
        assertThrows(IllegalStateException.class, () -> ((PaperPreparedJar) discarded).take());
        var taken = (PaperPreparedJar) preparer.prepare(jar);
        var contents = taken.take();
        assertThrows(IllegalStateException.class, () -> preparer.discard(taken), "a load that has it must not lose it");
        contents.file().getEntry("plugin.yml");
        assertEquals(List.of(), contents.close(builder));
        assertThrows(IllegalStateException.class, contents.file()::entries);
        Files.delete(jar);
    }

    @Test
    void everyProblemIsAnIntactPrepareFailureWithTheJarClosed() throws Exception {
        var classes = TestJars.classes(work);
        refused("text.jar", Files.writeString(work.resolve("text.jar"), "no zip"), "ZipException");
        refused("empty.jar", TestJars.zip(work.resolve("empty.jar"), Map.of("a.txt", new byte[1])), "neither paper-plugin.yml nor plugin.yml");
        refused("server.jar", TestJars.zip(work.resolve("server.jar"), Map.of("META-INF/versions.list", new byte[1])), "server jar");
        refused("Nomain", TestJars.zip(work.resolve("nomain.jar"), Map.of("plugin.yml", TestJars.spigot("Nomain").getBytes())), "tp.Main is not in the jar");
        refused("broken.jar", TestJars.zip(work.resolve("broken.jar"), Map.of("plugin.yml", "name: [".getBytes())), "InvalidDescriptionException");
        refused("spark", TestJars.zip(work.resolve("spark.jar"),
            Map.of("plugin.yml", "name: spark\nversion: 1\nmain: me.lucko.spark.bukkit.BukkitSparkPlugin\n".getBytes())), "spark");
        var future = new LinkedHashMap<>(classes);
        var main = classes.get("tp/Main.class").clone();
        main[7] = 120;
        future.put("tp/Main.class", main);
        future.put("plugin.yml", TestJars.spigot("Future").getBytes());
        refused("Future", TestJars.zip(work.resolve("future.jar"), future), "needs Java 76");
        refused("BadLoader", TestJars.jar(work, "badloader.jar", "paper-plugin.yml", TestJars.paper("BadLoader", "loader: tp.Bad")), "no mirror");
        refused("BadOpen", TestJars.jar(work, "badopen.jar", "paper-plugin.yml", TestJars.paper("BadOpen", "loader: tp.Bad", "has-open-classloader: true")), "no mirror");
        refused("NotLoader", TestJars.jar(work, "notloader.jar", "paper-plugin.yml", TestJars.paper("NotLoader", "loader: tp.Boot")), "does not extend");
        refused("BadLib", TestJars.jar(work, "badlib.jar", "plugin.yml", TestJars.spigot("BadLib", "libraries: ['gone:gone:1']")), "cannot resolve");
        refused("missing.jar", work.resolve("missing.jar"), "NoSuchFileException");
    }

    @Test
    void aDamagedEntryIsFoundBeforeAnyPluginCodeRuns() throws Exception {
        var jar = TestJars.jar(work, "torn.jar", "paper-plugin.yml", TestJars.paper("Torn", "loader: tp.Good"));
        var bytes = Files.readAllBytes(jar);
        int end = bytes.length - 22;
        int central = (bytes[end + 16] & 0xff) | (bytes[end + 17] & 0xff) << 8 | (bytes[end + 18] & 0xff) << 16;
        for (int at = central; at < end; ) {
            int name = (bytes[at + 28] & 0xff) | (bytes[at + 29] & 0xff) << 8;
            if (new String(bytes, at + 46, name).equals("tp/Boot.class")) bytes[at + 16] ^= 1;
            at += 46 + name + ((bytes[at + 30] & 0xff) | (bytes[at + 31] & 0xff) << 8);
        }
        Files.write(jar, bytes);
        refused("Torn", jar, "damaged entry tp/Boot.class");
        assertNull(System.getProperty(TestJars.LOADER_RAN));
    }

    private static Set<PluginId> ids(String... names) {
        return java.util.Arrays.stream(names).map(PluginId::new).collect(java.util.stream.Collectors.toSet());
    }

    private void refused(String id, Path jar, String text) throws IOException {
        var problem = assertThrows(EngineException.class, () -> preparer.prepare(jar), jar.toString());
        assertEquals(new PluginId(id), problem.id());
        assertEquals(Step.PREPARE, problem.step());
        assertEquals(Left.INTACT, problem.left());
        assertTrue(problem.ticket().isEmpty());
        assertTrue(problem.getMessage().contains(text), problem.getMessage());
        assertInstanceOf(PlainCause.class, problem.getCause(), "no exception of plugin code is kept");
        assertEquals(0, problem.getSuppressed().length);
        Files.deleteIfExists(jar);
        nothingIsLeftInAnyServerList();
    }

    @Test
    void theLoaderFinderFindsProvidedLibraryAndZombieLoadersOnce() throws Exception {
        var jar = TestJars.jar(work, "find.jar", "paper-plugin.yml", TestJars.paper("Find", "has-open-classloader: true"));
        var internals = Internals.resolve().classLoaders();
        var built = ((PaperPreparedJar) preparer.prepare(jar)).take().built(builder);
        var finder = LoaderFinder.live(internals, () -> STORAGE.getGlobalGroup().getClassLoaders());
        var loader = (io.papermc.paper.plugin.entrypoint.classloader.PaperPluginClassLoader) built.providers().loader();
        assertEquals(List.of(loader, internals.paperLibraries(loader)), finder.find(built.meta(), null, loader));
        assertEquals(List.of(loader, internals.paperLibraries(loader)), finder.find(built.meta(), null, null), "by its meta alone");
        try (var again = new JarFile(jar.toFile())) {
            assertEquals(List.of(), finder.find(PluginFileType.PAPER.getConfig(again), null, null), "an equal meta of another object");
        }
        assertEquals(List.of(), built.close(builder));
    }
}
