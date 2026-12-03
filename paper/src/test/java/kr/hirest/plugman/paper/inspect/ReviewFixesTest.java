package kr.hirest.plugman.paper.inspect;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.core.platform.InvalidPluginException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static kr.hirest.plugman.paper.inspect.Jars.Cls;
import static kr.hirest.plugman.paper.inspect.Jars.Kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** One test per finding of the L5 review that concerns the inspector. */
class ReviewFixesTest {
    private static final String COMPOSE = "()Lio/papermc/paper/plugin/lifecycle/event/types/LifecycleEventType$Prioritizable;";
    private static final String ENTRY_ADD = "()Lio/papermc/paper/registry/event/RegistryEntryAddEventType;";

    private final List<String> debug = new ArrayList<>();
    private final Set<String> live = new HashSet<>();
    private final Set<String> asked = new TreeSet<>();
    private final PaperJarInspector inspector = new PaperJarInspector(running -> List.of(), (registry, key) -> {
        asked.add(registry + "|" + key);
        return live.contains(registry + "|" + key);
    }, Jars.API, debug::add);

    @TempDir
    Path dir;

    private static Cls main() {
        return Cls.of("a.Main");
    }

    private static PluginInfo running(Path jar, PluginKind kind) {
        return new PluginInfo(new PluginId("P"), "1.0", kind, PluginState.ENABLED, false, List.of(), "", jar, Set.of(), Set.of(), Set.of(), Set.of(),
            List.of());
    }

    private Map<Feature, FeatureFinding> inspect(Map<String, byte[]> entries, Op op, PluginKind runningKind) throws IOException {
        var jar = Jars.jar(dir.resolve("p" + System.nanoTime() + ".jar"), entries);
        var info = runningKind == null ? Optional.<PluginInfo>empty() : Optional.of(running(jar, runningKind));
        return inspector.inspect(jar, op, info).stream().collect(Collectors.toMap(FeatureFinding::feature, f -> f));
    }

    private Map<Feature, FeatureFinding> inspect(Map<String, byte[]> entries) throws IOException {
        return inspect(entries, Op.LOAD, null);
    }

    private static Map<String, byte[]> paper(String extraYaml, Cls... classes) {
        return Jars.with(Jars.paper("P", "a.Main", "b.Boot", extraYaml), classes);
    }

    private static Cls discovery() {
        return Cls.of("b.Boot").field(Jars.LIFECYCLE, "DATAPACK_DISCOVERY", "java.lang.Object");
    }

    private static Cls composing(String name, String registry) {
        return Cls.of(name).field(Jars.REGISTRY_EVENTS, registry, Jars.PROVIDER).call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE);
    }

    // ---- 17 and 18: nothing in a jar may crash or exhaust the plan ----

    private static String tool(String name) {
        var exe = Path.of(System.getProperty("java.home"), "bin", name);
        return Files.exists(exe) || Files.exists(Path.of(exe + ".exe")) ? exe.toString() : null;
    }

    private static void run(String... command) throws Exception {
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        var output = new String(process.getInputStream().readAllBytes());
        assertTrue(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0, String.join(" ", command) + "\n" + output);
    }

    /** A signed jar of the entries in which one class was changed after signing. */
    private Path tamperedSignedJar(Map<String, byte[]> entries, String changed) throws Exception {
        var keytool = tool("keytool");
        var jarsigner = tool("jarsigner");
        assumeTrue(keytool != null && jarsigner != null, "the JDK tools keytool and jarsigner are needed to sign a jar");
        var store = dir.resolve("keys.p12");
        run(keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=test", "-validity", "2",
            "-keystore", store.toString(), "-storetype", "PKCS12", "-storepass", "changeit");
        var signed = Jars.jar(dir.resolve("signed.jar"), entries);
        run(jarsigner, "-keystore", store.toString(), "-storepass", "changeit", "-digestalg", "SHA-384", signed.toString(), "t");
        var tampered = dir.resolve("tampered.jar");
        try (var in = new ZipFile(signed.toFile()); var out = new ZipOutputStream(Files.newOutputStream(tampered))) {
            for (var entry : java.util.Collections.list(in.entries())) {
                out.putNextEntry(new ZipEntry(entry.getName()));
                var bytes = in.getInputStream(entry).readAllBytes();
                out.write(entry.getName().equals(changed) ? Cls.of("a.Other").bytes() : bytes);
                out.closeEntry();
            }
        }
        return tampered;
    }

    @Test
    void aSignedClassThatWasChangedIsSkippedAndNeverEscapesAsASecurityException() throws Exception {
        var entries = Jars.with(Jars.plugin("P", "a.Main", ""), main().call("java.lang.Thread", "start", "()V", Kind.VIRTUAL), Cls.of("a.Bad"));
        var jar = tamperedSignedJar(entries, "a/Bad.class");
        var found = inspector.inspect(jar, Op.LOAD, Optional.empty());
        assertEquals(List.of(Feature.OWN_THREADS), found.stream().map(FeatureFinding::feature).toList());
        assertEquals(1, debug.size());
        assertTrue(debug.get(0).contains("a/Bad.class"), debug.get(0));
        assertEquals(new PluginId("P"), inspector.descriptor(jar).id());
    }

    // ---- 8: what the server checks when it creates the plugin ----

    private static PaperJarInspector strict(String minimum) {
        return new PaperJarInspector(running -> List.of(), (registry, key) -> true, new ApiRange(minimum, "26.3"), line -> { });
    }

    private String refusal(PaperJarInspector inspector, Map<String, byte[]> entries) throws IOException {
        var jar = Jars.jar(dir.resolve("a" + System.nanoTime() + ".jar"), entries);
        var e = assertThrows(InvalidPluginException.class, () -> inspector.descriptor(jar));
        assertEquals(InvalidPluginException.class, assertThrows(IOException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty())).getClass());
        return e.getMessage();
    }

    @Test
    void anApiVersionThatTheServerWouldRefuseIsRefusedWithItsText() throws IOException {
        var any = strict("none");
        assertTrue(refusal(any, Jars.with(Jars.plugin("P", "a.Main", "api-version: '99.0'\n"), main())).contains("Unsupported API version 99.0"));
        assertTrue(refusal(any, Jars.with(Jars.plugin("P", "a.Main", "api-version: abc\n"), main())).contains("'abc' is not of the format"));
        assertTrue(refusal(strict("1.20"), Jars.with(Jars.plugin("P", "a.Main", "api-version: '1.13'\n"), main())).contains("is lower than the minimum"));
        assertTrue(refusal(strict("1.20"), Jars.with(Jars.plugin("P", "a.Main", ""), main())).contains("is lower than the minimum"), "no api-version is the oldest");
        for (var accepted : List.of("api-version: '26.3'\n", "api-version: '1.13'\n", "api-version: '26.2.1'\n", "")) {
            assertEquals(new PluginId("P"), any.descriptor(Jars.jar(dir.resolve("ok" + accepted.length() + ".jar"),
                Jars.with(Jars.plugin("P", "a.Main", accepted), main()))).id(), accepted);
        }
    }

    @Test
    void theMainClassMustBeInTheJarUnlessLibrariesOrALoaderCanHoldIt() throws IOException {
        assertTrue(refusal(inspector, Jars.plugin("P", "a.Main", "")).contains("the main class a.Main is not in the jar"));
        assertTrue(refusal(inspector, Jars.paper("P", "a.Main", null, "")).contains("the main class a.Main is not in the jar"));
        for (var entries : List.of(Jars.plugin("P", "a.Main", "libraries: [g:a:1]\n"),
            Jars.with(Jars.plugin("P", "a.Main", "paper-plugin-loader: a.Loader\n"), Cls.of("a.Loader")),
            Jars.with(Jars.paper("P", "a.Main", null, "loader: a.Loader\n"), Cls.of("a.Loader")))) {
            assertEquals(new PluginId("P"), inspector.descriptor(Jars.jar(dir.resolve("m" + System.nanoTime() + ".jar"), entries)).id());
        }
    }

    @Test
    void everythingThatIsAPropertyOfTheJarIsAnInvalidPluginException() throws IOException {
        assertTrue(refusal(inspector, Map.of("a/Main.class", main().bytes())).contains("not a plugin"));
        assertTrue(refusal(inspector, Jars.plugin("spark", "me.lucko.spark.bukkit.BukkitSparkPlugin", "")).contains("bundles spark"));
        assertTrue(refusal(inspector, Map.of("plugin.yml", Jars.text("version: 1\nmain: a.Main\n"))).contains("name is not defined"));
    }

    @Test
    void warmUpEntersVersionsWithoutFailingOnTextThatIsNoVersion() throws IOException {
        inspector.warmUp(List.of("1.21", "26.3", "abc", "", "1"));
        var yaml = "api-version: '1.21'\n";
        var d = inspector.descriptor(Jars.jar(dir.resolve("w.jar"), Jars.with(Jars.paper("P", "a.Main", null, ""), main())));
        assertEquals(new PluginId("P"), d.id());
    }

    private PaperJarInspector inspectorWithFormat(int format) {
        return new PaperJarInspector(running -> List.of(), new LiveRegistries() {
            @Override
            public boolean has(String registry, String key) {
                return false;
            }

            @Override
            public int dataPackFormat() {
                return format;
            }
        }, Jars.API, debug::add);
    }

    @Test
    void minAndMaxFormatDecideWhenTheyAreThereAndFormatsOnlyOtherwise() throws IOException {
        var entries = paper("", main(), discovery());
        entries.put("pack.mcmeta", Jars.text("{\"overlays\":{\"entries\":["
            + "{\"directory\":\"both\",\"formats\":[48,81],\"min_format\":48,\"max_format\":200},"
            + "{\"directory\":\"old\",\"formats\":[48,81]}]}}"));
        entries.put("both/data/my/enchantment/both.json", Jars.text("{}"));
        entries.put("old/data/my/enchantment/old.json", Jars.text("{}"));
        var jar = Jars.jar(dir.resolve("n2.jar"), entries);
        var found = inspectorWithFormat(100).inspect(jar, Op.LOAD, Optional.empty()).stream()
            .filter(f -> f.feature() == Feature.DATAPACK_REGISTRY).findFirst().orElseThrow();
        assertEquals("my:both (enchantment)", found.evidence());
    }

    @Test
    void aPaperPluginWhoseBootstrapperOrLoaderClassIsNotInTheJarCannotLoad() throws IOException {
        assertTrue(refusal(inspector, Jars.with(Jars.paper("P", "a.Main", "b.Boot", ""), main())).contains("the bootstrapper class b.Boot is not in the jar"));
        assertTrue(refusal(inspector, Jars.with(Jars.paper("P", "a.Main", null, "loader: a.Loader\n"), main())).contains("the loader class a.Loader is not in the jar"));
        assertTrue(refusal(inspector, Jars.with(Jars.plugin("P", "a.Main", "paper-plugin-loader: a.Loader\n"), main())).contains("the loader class a.Loader is not in the jar"));
        var withLoader = Jars.with(Jars.paper("P", "a.Main", "b.Boot", "loader: a.Loader\n"), main(), Cls.of("a.Loader"));
        assertEquals(new PluginId("P"), inspector.descriptor(Jars.jar(dir.resolve("n8.jar"), withLoader)).id(), "a library of the loader may hold the bootstrapper");
    }

    @Test
    void anOverlayThatNamesFormatsCountsOnlyForTheFormatOfTheServer() throws IOException {
        var entries = paper("", main(), discovery());
        entries.put("pack.mcmeta", Jars.text("{\"overlays\":{\"entries\":["
            + "{\"directory\":\"old\",\"formats\":[1,5]},"
            + "{\"directory\":\"mid\",\"min_format\":[10,0],\"max_format\":12},"
            + "{\"directory\":\"new\",\"formats\":{\"min_inclusive\":20,\"max_inclusive\":30}},"
            + "{\"directory\":\"single\",\"formats\":15},"
            + "{\"directory\":\"always\"}]}}"));
        for (var name : List.of("old", "mid", "new", "single", "always")) entries.put(name + "/data/my/enchantment/" + name + ".json", Jars.text("{}"));
        var expected = Map.of(-1, "my:always (enchantment), my:mid (enchantment), my:new (enchantment) (+2 more)", 3, "my:always (enchantment), my:old (enchantment)",
            11, "my:always (enchantment), my:mid (enchantment)", 15, "my:always (enchantment), my:single (enchantment)",
            25, "my:always (enchantment), my:new (enchantment)");
        expected.forEach((format, evidence) -> {
            var formats = new PaperJarInspector(running -> List.of(), new LiveRegistries() {
                @Override
                public boolean has(String registry, String key) {
                    return false;
                }

                @Override
                public int dataPackFormat() {
                    return format;
                }
            }, Jars.API, debug::add);
            try {
                var jar = Jars.jar(dir.resolve("f" + format + ".jar"), entries);
                var found = formats.inspect(jar, Op.LOAD, Optional.empty()).stream().filter(f -> f.feature() == Feature.DATAPACK_REGISTRY).findFirst().orElseThrow();
                assertEquals(Support.REFUSED, found.support(), "format " + format);
                assertEquals(evidence, found.evidence(), "format " + format);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    // ---- 1, 10: dependencies of a paper descriptor ----

    @Test
    void aLoadAfterEntryWithoutClasspathOrRequirementIsOnlyLoadBefore() throws IOException {
        var yaml = """
            dependencies:
              bootstrap:
                Early:
                  load: BEFORE
                EarlySoft:
                  load: BEFORE
                  required: false
              server:
                Later:
                  load: AFTER
                  required: false
                  join-classpath: false
                Joined:
                  load: AFTER
                  required: false
                Hard:
                  load: AFTER
            """;
        var d = inspector.descriptor(Jars.jar(dir.resolve("p.jar"), Jars.with(Jars.paper("P", "a.Main", null, yaml), main())));
        assertEquals(Set.of(new PluginId("Joined")), d.optional().stream().filter(id -> !id.name().startsWith("Early")).collect(Collectors.toSet()));
        assertEquals(Set.of(new PluginId("Later"), new PluginId("Joined"), new PluginId("Hard")), d.loadBefore());
        assertFalse(d.optional().contains(new PluginId("Later")));
        assertTrue(d.required().contains(new PluginId("Hard")));
        assertTrue(d.required().contains(new PluginId("Early")), "a required bootstrap dependency is a required dependency");
        assertTrue(d.optional().contains(new PluginId("EarlySoft")));
    }

    @Test
    void blankNamesInSoftListsAreSkippedButABlankDependIsAnError() throws IOException {
        var soft = Jars.jar(dir.resolve("s.jar"), Jars.with(Jars.plugin("P", "a.Main", "softdepend: ['']\nloadbefore: ['', 'X']\n"), main()));
        var d = inspector.descriptor(soft);
        assertEquals(Set.of(), d.optional());
        assertEquals(Set.of(new PluginId("X")), d.loadBefore());
        var hard = Jars.jar(dir.resolve("h.jar"), Jars.with(Jars.plugin("P", "a.Main", "depend: ['']\n"), main()));
        assertThrows(IOException.class, () -> inspector.descriptor(hard));
    }

    // ---- 9: the kind of the running version ----

    @Test
    void registryWorksOnReloadOnlyWhenTheRunningVersionIsAPaperPlugin() throws IOException {
        var entries = paper("", main(), composing("b.Boot", "ENCHANTMENT").call(Jars.PROVIDER, "entryAdd", ENTRY_ADD, Kind.INTERFACE));
        for (var op : List.of(Op.RELOAD, Op.RESTART, Op.ENABLE)) {
            var fromBukkit = inspect(entries, op, PluginKind.BUKKIT);
            assertEquals(Support.FORCE_ONLY, fromBukkit.get(Feature.REGISTRY).support(), op.name());
            assertEquals(Support.REFUSED, fromBukkit.get(Feature.REGISTRY_MODIFY).support(), op.name());
            var fromPaper = inspect(entries, op, PluginKind.PAPER);
            assertEquals(Support.WORKS, fromPaper.get(Feature.REGISTRY).support(), op.name());
            assertEquals(Support.WORKS, fromPaper.get(Feature.REGISTRY_MODIFY).support(), op.name());
        }
        assertEquals(Support.FORCE_ONLY, inspect(entries, Op.RELOAD, null).get(Feature.REGISTRY).support(), "nothing was bootstrapped");
    }

    @Test
    void theRegistryNamesBelongToTheFeatureThatUsesThem() throws IOException {
        var boot = Cls.of("b.Boot").construct("b.Compose").construct("b.Add");
        var entries = paper("", main(), boot, composing("b.Compose", "ENCHANTMENT"), Cls.of("b.Add").field(Jars.REGISTRY_EVENTS, "DIALOG", Jars.PROVIDER)
            .call(Jars.PROVIDER, "entryAdd", ENTRY_ADD, Kind.INTERFACE));
        var found = inspect(entries);
        assertEquals("enchantment", found.get(Feature.REGISTRY).evidence());
        assertEquals("dialog", found.get(Feature.REGISTRY_MODIFY).evidence());
    }

    // ---- 11, 16: what the reach can and cannot know ----

    @Test
    void aBootstrapperFromALibraryIsReportedBecauseItsFindingsAreUnknown() throws IOException {
        var loader = "loader: c.Loader\n";
        var missing = inspect(paper(loader, main(), Cls.of("c.Loader")));
        assertEquals("bootstrapper b.Boot comes from a library: registries, tags and data packs unknown, loader c.Loader",
            missing.get(Feature.LIBRARY_LOADER).evidence());
        var base = inspect(paper(loader, main(), Cls.of("c.Loader"), Cls.of("b.Boot").extending("lib.Base")));
        assertEquals("bootstrapper lib.Base comes from a library: registries, tags and data packs unknown, loader c.Loader",
            base.get(Feature.LIBRARY_LOADER).evidence());
        var server = inspect(paper(loader, main(), Cls.of("c.Loader"), Cls.of("b.Boot").implementing("io.papermc.paper.plugin.bootstrap.PluginBootstrap")));
        assertEquals("loader c.Loader", server.get(Feature.LIBRARY_LOADER).evidence());
    }

    @Test
    void aStringWithoutAPackageSeparatorIsNoClassReference() throws IOException {
        var entries = paper("", main(), Cls.of("b.Boot").string("a"));
        entries.put("a.class", composing("a", "ENCHANTMENT").bytes());
        assertFalse(inspect(entries).containsKey(Feature.REGISTRY));
        var named = paper("", main(), Cls.of("b.Boot").string("c.d"), composing("c.d", "ENCHANTMENT"));
        assertTrue(inspect(named).containsKey(Feature.REGISTRY), "control");
    }

    // ---- 15: which classes decide the class version ----

    @Test
    void theClassVersionIsOnlyThatOfTheMainBootstrapperAndLoaderClassesAndTheirSupertypes() throws IOException {
        var unrelated = Jars.with(Jars.paper("P", "a.Main", "b.Boot", "loader: c.Loader\n"), Cls.of("a.Main").version(61), Cls.of("b.Boot").version(62),
            Cls.of("c.Loader").version(63), Cls.of("lib.Future").version(70));
        assertEquals(63, inspector.descriptor(Jars.jar(dir.resolve("u.jar"), unrelated)).classVersion());
        var supers = Jars.with(Jars.plugin("P", "a.Main", ""), Cls.of("a.Main").version(61).extending("a.Base"), Cls.of("a.Base").version(66)
            .implementing("a.Face"), Cls.of("a.Face").version(67));
        assertEquals(67, inspector.descriptor(Jars.jar(dir.resolve("s.jar"), supers)).classVersion());
    }

    // ---- 12, 13, 7: data packs ----

    @Test
    void jsonWhoseIdTheServerWouldIgnoreIsNeitherAskedNorMissing() throws IOException {
        var entries = paper("", main(), discovery());
        entries.put("pack.mcmeta", Jars.text("{}"));
        entries.put("data/my/enchantment/ok.json", Jars.text("{}"));
        entries.put("data/my/enchantment/Sharp.json", Jars.text("{}"));
        entries.put("data/my/enchantment/my copy.json", Jars.text("{}"));
        entries.put("data/My/enchantment/x.json", Jars.text("{}"));
        entries.put("data/my/enchantment/sub/Deep.json", Jars.text("{}"));
        live.add("minecraft:enchantment|my:ok");
        var found = inspect(entries).get(Feature.DATAPACK_REGISTRY);
        assertEquals(Support.WORKS, found.support());
        assertEquals("my:ok (enchantment)", found.evidence());
        assertEquals(Set.of("minecraft:enchantment|my:ok"), asked);
    }

    @Test
    void theJarRootIsAPackOnlyWithARootPackMcmetaAndSeveralPacksNeedOnlyOneToBeComplete() throws IOException {
        var noRoot = paper("", main(), discovery());
        noRoot.put("data/my/enchantment/x.json", Jars.text("{}"));
        noRoot.put("packs/a/pack.mcmeta", Jars.text("{}"));
        assertFalse(inspect(noRoot).containsKey(Feature.DATAPACK_REGISTRY));
        assertEquals(Set.of(), asked);

        var two = paper("", main(), discovery());
        two.put("packs/a/pack.mcmeta", Jars.text("{}"));
        two.put("packs/a/data/my/enchantment/old.json", Jars.text("{}"));
        two.put("packs/b/pack.mcmeta", Jars.text("{}"));
        two.put("packs/b/data/my/enchantment/new.json", Jars.text("{}"));
        live.add("minecraft:enchantment|my:new");
        var oneComplete = inspect(two).get(Feature.DATAPACK_REGISTRY);
        assertEquals(Support.WORKS, oneComplete.support());
        assertEquals("my:new (enchantment)", oneComplete.evidence());
        live.clear();
        var none = inspect(two).get(Feature.DATAPACK_REGISTRY);
        assertEquals(Support.REFUSED, none.support());
        assertEquals("my:new (enchantment), my:old (enchantment)", none.evidence());

        var single = paper("", main(), discovery());
        single.put("pack.mcmeta", Jars.text("{}"));
        single.put("data/my/enchantment/x.json", Jars.text("{}"));
        assertEquals(Support.REFUSED, inspect(single).get(Feature.DATAPACK_REGISTRY).support());
    }

    @Test
    void anOverlayDirectoryOfAPackIsPartOfThePack() throws IOException {
        var entries = paper("", main(), discovery());
        entries.put("pack.mcmeta", Jars.text("{\"pack\":{\"pack_format\":1},\"overlays\":{\"entries\":[{\"directory\":\"ov\",\"formats\":[1,99]}]}}"));
        entries.put("ov/data/my/enchantment/x.json", Jars.text("{}"));
        entries.put("other/data/my/enchantment/y.json", Jars.text("{}"));
        var found = inspect(entries).get(Feature.DATAPACK_REGISTRY);
        assertEquals(Support.REFUSED, found.support());
        assertEquals("my:x (enchantment)", found.evidence());
        live.add("minecraft:enchantment|my:x");
        assertEquals(Support.WORKS, inspect(entries).get(Feature.DATAPACK_REGISTRY).support());
    }
}
