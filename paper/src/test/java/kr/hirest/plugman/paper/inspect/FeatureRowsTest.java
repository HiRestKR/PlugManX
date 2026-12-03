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
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static kr.hirest.plugman.paper.inspect.Jars.Cls;
import static kr.hirest.plugman.paper.inspect.Jars.Kind;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One test per row of the support matrix that the inspector decides from the jar. */
class FeatureRowsTest {
    private static final String COMPOSE = "()Lio/papermc/paper/plugin/lifecycle/event/types/LifecycleEventType$Prioritizable;";
    private final List<String> debug = new java.util.ArrayList<>();
    private final Set<String> liveEntries = new HashSet<>();
    private final Set<String> askedEntries = new TreeSet<>();
    private final PaperJarInspector inspector = new PaperJarInspector(running -> List.of(), (registry, key) -> {
        askedEntries.add(registry + "|" + key);
        return liveEntries.contains(registry + "|" + key);
    }, Jars.API, debug::add);

    @TempDir
    Path dir;

    private Map<Feature, FeatureFinding> inspect(Map<String, byte[]> entries, Op op) throws IOException {
        var jar = Jars.jar(dir.resolve("p" + entries.hashCode() + ".jar"), entries);
        var reloading = op == Op.RELOAD || op == Op.RESTART || op == Op.ENABLE;
        Optional<PluginInfo> running = reloading ? Optional.of(new PluginInfo(new PluginId("P"), "1.0", PluginKind.PAPER, PluginState.ENABLED, false,
            List.of(), "", jar, Set.of(), Set.of(), Set.of(), Set.of(), List.of())) : Optional.empty();
        return inspector.inspect(jar, op, running).stream().collect(Collectors.toMap(FeatureFinding::feature, f -> f));
    }

    private static Map<String, byte[]> paper(String bootstrapper, String extraYaml, Cls... classes) {
        return Jars.with(Jars.paper("P", "a.Main", bootstrapper, extraYaml), classes);
    }

    private static Map<String, byte[]> yml(String extraYaml, Cls... classes) {
        return Jars.with(Jars.plugin("P", "a.Main", extraYaml), classes);
    }

    private static Cls main() {
        return Cls.of("a.Main");
    }

    private static Cls composing(String name) {
        return Cls.of(name).field(Jars.REGISTRY_EVENTS, "ENCHANTMENT", Jars.PROVIDER).call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE);
    }

    @Test
    void commandsOfThePluginAndOfTheBootstrapper() throws IOException {
        var found = inspect(paper("b.Boot", "", main().field(Jars.LIFECYCLE, "COMMANDS", "java.lang.Object"),
            Cls.of("b.Boot").field(Jars.LIFECYCLE, "COMMANDS", "java.lang.Object")), Op.LOAD);
        assertEquals("a.Main", found.get(Feature.COMMANDS_PLUGIN).evidence());
        assertEquals("b.Boot", found.get(Feature.COMMANDS_BOOTSTRAP).evidence());
        assertEquals(Support.WORKS, found.get(Feature.COMMANDS_PLUGIN).support());
        var only = inspect(paper(null, "", main().call("a.Main", "registerCommand",
            "(Ljava/lang/String;Lio/papermc/paper/command/brigadier/BasicCommand;)V", Kind.VIRTUAL)), Op.LOAD);
        assertTrue(only.containsKey(Feature.COMMANDS_PLUGIN));
        assertFalse(only.containsKey(Feature.COMMANDS_BOOTSTRAP));
    }

    @Test
    void aPluginYmlCommandThatIsAVanillaLabelOrAliasIsAnOverride() throws IOException {
        var yaml = "commands:\n  tp:\n    aliases: [warp, time]\n  mine:\n    description: x\n";
        var found = inspect(yml(yaml, main()), Op.LOAD);
        assertEquals("time, tp", found.get(Feature.COMMAND_OVERRIDE).evidence());
        assertFalse(inspect(yml("commands:\n  mine: {}\n", main()), Op.LOAD).containsKey(Feature.COMMAND_OVERRIDE));
    }

    @Test
    void rawDispatcherRecipesAndServices() throws IOException {
        var found = inspect(yml("", main().call("com.mojang.brigadier.CommandDispatcher", "register",
                "(Lcom/mojang/brigadier/builder/LiteralArgumentBuilder;)Lcom/mojang/brigadier/tree/LiteralCommandNode;", Kind.VIRTUAL)
                .call("org.bukkit.Bukkit", "addRecipe", "(Lorg/bukkit/inventory/Recipe;)Z", Kind.STATIC)
                .call("org.bukkit.plugin.ServicesManager", "register", "(Ljava/lang/Class;Ljava/lang/Object;Lorg/bukkit/plugin/Plugin;"
                    + "Lorg/bukkit/plugin/ServicePriority;)V", Kind.INTERFACE)), Op.RELOAD);
        assertEquals("a.Main", found.get(Feature.RAW_COMMANDS).evidence());
        assertEquals("a.Main", found.get(Feature.RECIPES).evidence());
        assertEquals("a.Main", found.get(Feature.SERVICE_PROVIDER).evidence());
        assertFalse(found.containsKey(Feature.PERMISSION_PROVIDER));
    }

    @Test
    void tagsAndDatapackDiscoveryNeedDataAndPackMcmetaCountsToo() throws IOException {
        var boot = Cls.of("b.Boot").field(Jars.LIFECYCLE, "TAGS", "java.lang.Object").field(Jars.LIFECYCLE, "DATAPACK_DISCOVERY", "java.lang.Object");
        var entries = paper("b.Boot", "", main(), boot);
        entries.put("pack.mcmeta", Jars.text("{}"));
        for (var op : List.of(Op.LOAD, Op.RELOAD)) {
            var found = inspect(entries, op);
            assertEquals(Support.NEEDS_DATA, found.get(Feature.TAGS).support());
            assertEquals("b.Boot", found.get(Feature.TAGS).evidence());
            assertEquals(Support.NEEDS_DATA, found.get(Feature.DATAPACK).support());
            assertEquals("b.Boot, pack.mcmeta", found.get(Feature.DATAPACK).evidence());
        }
        var tagMethod = paper("b.Boot", "", main(), Cls.of("b.Boot").call("io.papermc.paper.plugin.lifecycle.event.types.TagEventTypeProvider",
            "preFlatten", "(Lio/papermc/paper/registry/RegistryKey;)Lio/papermc/paper/plugin/lifecycle/event/types/LifecycleEventType$Prioritizable;",
            Kind.INTERFACE));
        assertTrue(inspect(tagMethod, Op.LOAD).containsKey(Feature.TAGS));
    }

    private static final Cls DISCOVERY = Cls.of("b.Boot").field(Jars.LIFECYCLE, "DATAPACK_DISCOVERY", "java.lang.Object");

    private static Map<String, byte[]> withPackFiles(Map<String, byte[]> entries) {
        entries.put("pack.mcmeta", Jars.text("{}"));
        entries.put("pack/pack.mcmeta", Jars.text("{}"));
        entries.put("pack/data/my/enchantment/sharp.json", Jars.text("{}"));
        entries.put("pack/data/my/enchantment/nested/deep.json", Jars.text("{}"));
        entries.put("data/my/worldgen/biome/b.json", Jars.text("{}"));
        entries.put("data/my/recipe/r.json", Jars.text("{}"));
        entries.put("data/my/tags/item/t.json", Jars.text("{}"));
        entries.put("other/data/my/damage_type/d.json", Jars.text("{}"));
        return entries;
    }

    @Test
    void aPackMcmetaAloneIsNoDataPackAndNothingIsAskedAboutItsJson() throws IOException {
        var packFiles = List.of(yml("", main()), paper("b.Boot", "", main(), Cls.of("b.Boot")),
            paper("b.Boot", "", main().field(Jars.LIFECYCLE, "DATAPACK_DISCOVERY", "java.lang.Object"), Cls.of("b.Boot")),
            Jars.with(Jars.plugin("P", "a.Main", ""), main().field(Jars.LIFECYCLE, "DATAPACK_DISCOVERY", "java.lang.Object")));
        for (var entries : packFiles) {
            var found = inspect(withPackFiles(entries), Op.LOAD);
            assertFalse(found.containsKey(Feature.DATAPACK), found.toString());
            assertFalse(found.containsKey(Feature.DATAPACK_REGISTRY), found.toString());
        }
        assertEquals(Set.of(), askedEntries);
    }

    @Test
    void aBundledPackWithRegistryJsonWorksWhenTheLiveRegistriesHoldEveryEntry() throws IOException {
        var entries = withPackFiles(paper("b.Boot", "", main(), DISCOVERY));
        liveEntries.addAll(List.of("minecraft:enchantment|my:sharp", "minecraft:enchantment|my:nested/deep", "minecraft:worldgen/biome|my:b"));
        for (var op : List.of(Op.LOAD, Op.RELOAD, Op.RESTART, Op.ENABLE)) {
            var found = inspect(entries, op);
            assertEquals(Support.WORKS, found.get(Feature.DATAPACK_REGISTRY).support(), op.name());
            assertEquals("my:b (worldgen/biome), my:nested/deep (enchantment), my:sharp (enchantment)", found.get(Feature.DATAPACK_REGISTRY).evidence());
            assertEquals(Support.NEEDS_DATA, found.get(Feature.DATAPACK).support());
            assertEquals("b.Boot, pack.mcmeta, pack/pack.mcmeta", found.get(Feature.DATAPACK).evidence());
        }
        assertEquals(liveEntries, askedEntries, "exactly the json of fixed registries is asked about, with the server's ids");
    }

    @Test
    void aBundledPackIsRefusedWithTheMissingKeysWhenTheLiveRegistriesLackOne() throws IOException {
        var entries = withPackFiles(paper("b.Boot", "", main(), DISCOVERY));
        liveEntries.addAll(List.of("minecraft:enchantment|my:sharp", "minecraft:worldgen/biome|my:b"));
        for (var op : List.of(Op.LOAD, Op.RELOAD)) {
            var found = inspect(entries, op).get(Feature.DATAPACK_REGISTRY);
            assertEquals(Support.WORKS, found.support(), op.name() + ": the pack in the jar root is complete");
            assertEquals("my:b (worldgen/biome)", found.evidence());
        }
        liveEntries.clear();
        var all = inspect(entries, Op.LOAD).get(Feature.DATAPACK_REGISTRY);
        assertEquals(Support.REFUSED, all.support());
        assertEquals("my:b (worldgen/biome), my:nested/deep (enchantment), my:sharp (enchantment)", all.evidence());
    }

    @Test
    void jsonOfReloadableRegistriesIsNoRegistryFinding() throws IOException {
        var entries = paper("b.Boot", "", main(), DISCOVERY);
        entries.put("data/my/recipe/r.json", Jars.text("{}"));
        entries.put("data/my/loot_table/l.json", Jars.text("{}"));
        entries.put("data/my/tags/item/t.json", Jars.text("{}"));
        var found = inspect(entries, Op.LOAD);
        assertTrue(found.containsKey(Feature.DATAPACK));
        assertFalse(found.containsKey(Feature.DATAPACK_REGISTRY));
        assertEquals(Set.of(), askedEntries);
    }

    @Test
    void worldGuardFlagsCountOnlyInReachableCodeAndNotInWorldGuardItself() throws IOException {
        var registry = "com.sk89q.worldguard.protection.flags.registry.FlagRegistry";
        for (var call : List.of("register", "registerAll")) {
            for (var owner : List.of(registry, "com.sk89q.worldguard.protection.flags.registry.SimpleFlagRegistry")) {
                var flags = Cls.of("shaded.lib.Flags").call(owner, call, "(Lcom/sk89q/worldguard/protection/flags/Flag;)V", Kind.INTERFACE);
                assertFalse(inspect(yml("", main(), flags), Op.RELOAD).containsKey(Feature.WORLDGUARD_FLAGS), "nothing reaches it");
                var found = inspect(yml("", main().construct("shaded.lib.Flags"), flags), Op.RELOAD).get(Feature.WORLDGUARD_FLAGS);
                assertEquals(new FeatureFinding(new PluginId("P"), Feature.WORLDGUARD_FLAGS, Support.FORCE_ONLY, "shaded.lib.Flags"), found);
                assertEquals(found, inspect(yml("", main().construct("shaded.lib.Flags"), flags), Op.LOAD).get(Feature.WORLDGUARD_FLAGS));
                assertFalse(inspect(yml("", main().construct("shaded.lib.Flags"), flags, Cls.of(registry)), Op.RELOAD).containsKey(Feature.WORLDGUARD_FLAGS));
            }
        }
        var reads = main().call(registry, "get", "(Ljava/lang/String;)Lcom/sk89q/worldguard/protection/flags/Flag;", Kind.INTERFACE);
        assertFalse(inspect(yml("", reads), Op.RELOAD).containsKey(Feature.WORLDGUARD_FLAGS), "reading a flag is no registration");
    }

    @Test
    void worldGuardFlagsThatOnlyASubtypeRegistersAreOnlyPossible() throws IOException {
        var registry = "com.sk89q.worldguard.protection.flags.registry.FlagRegistry";
        var wrapper = Cls.of("shaded.Wrapper");
        var impl = Cls.of("shaded.Impl").implementing("shaded.Wrapper").call(registry, "register", "(Lcom/sk89q/worldguard/protection/flags/Flag;)V", Kind.INTERFACE);
        var found = inspect(yml("", main().construct("shaded.Wrapper"), wrapper, impl), Op.RELOAD);
        assertFalse(found.containsKey(Feature.WORLDGUARD_FLAGS));
        assertEquals(new FeatureFinding(new PluginId("P"), Feature.WORLDGUARD_FLAGS_POSSIBLE, Support.WORKS, "shaded.Impl"), found.get(Feature.WORLDGUARD_FLAGS_POSSIBLE));
        var sure = inspect(yml("", main().construct("shaded.Wrapper").construct("shaded.Impl"), wrapper, impl), Op.RELOAD);
        assertFalse(sure.containsKey(Feature.WORLDGUARD_FLAGS_POSSIBLE));
        assertEquals("shaded.Impl", sure.get(Feature.WORLDGUARD_FLAGS).evidence());
    }

    @Test
    void threadsCountOnlyInCodeThatTheMainClassTheLoaderOrTheBootstrapperReach() throws IOException {
        var pool = Cls.of("shaded.lib.Pool").call("java.util.concurrent.Executors", "newCachedThreadPool", "()Ljava/util/concurrent/ExecutorService;", Kind.STATIC);
        assertFalse(inspect(paper("b.Boot", "", main(), Cls.of("b.Boot"), pool), Op.LOAD).containsKey(Feature.OWN_THREADS));
        assertFalse(inspect(yml("", main(), pool), Op.LOAD).containsKey(Feature.OWN_THREADS));
        assertEquals("shaded.lib.Pool", inspect(yml("", main().construct("shaded.lib.Pool"), pool), Op.LOAD).get(Feature.OWN_THREADS).evidence());
        assertEquals("shaded.lib.Pool", inspect(paper("b.Boot", "", main(), Cls.of("b.Boot").construct("shaded.lib.Pool"), pool), Op.LOAD)
            .get(Feature.OWN_THREADS).evidence());
        assertEquals("shaded.lib.Pool", inspect(paper(null, "loader: a.Loader\n", main(), Cls.of("a.Loader").construct("shaded.lib.Pool"), pool),
            Op.LOAD).get(Feature.OWN_THREADS).evidence());
    }

    @Test
    void registryComposeAndEntryAddDependOnTheOperation() throws IOException {
        var boot = Cls.of("b.Boot").field(Jars.REGISTRY_EVENTS, "DAMAGE_TYPE", Jars.PROVIDER).call(Jars.PROVIDER, "entryAdd",
            "()Lio/papermc/paper/registry/event/RegistryEntryAddEventType;", Kind.INTERFACE)
            .call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE);
        var entries = paper("b.Boot", "", main(), boot);
        var load = inspect(entries, Op.LOAD);
        assertEquals(Support.FORCE_ONLY, load.get(Feature.REGISTRY).support());
        assertEquals("damage_type", load.get(Feature.REGISTRY).evidence());
        assertEquals(Support.REFUSED, load.get(Feature.REGISTRY_MODIFY).support());
        for (var op : List.of(Op.RELOAD, Op.RESTART, Op.ENABLE)) {
            var found = inspect(entries, op);
            assertEquals(Support.WORKS, found.get(Feature.REGISTRY).support(), op.name());
            assertEquals(Support.WORKS, found.get(Feature.REGISTRY_MODIFY).support(), op.name());
        }
        var old = paper("b.Boot", "", main(), Cls.of("b.Boot").field(Jars.REGISTRY_EVENTS, "DIALOG", Jars.PROVIDER)
            .call(Jars.PROVIDER + "Impl", "freeze", COMPOSE, Kind.VIRTUAL));
        assertEquals("dialog", inspect(old, Op.LOAD).get(Feature.REGISTRY).evidence());
    }

    @Test
    void registryNamesComeFromFieldsAndFromStringConstantsOfFieldNames() throws IOException {
        var reflective = Cls.of("b.Boot").field(Jars.REGISTRY_EVENTS, "ENCHANTMENT", Jars.PROVIDER).string("DIALOG").string("NOT_A_REGISTRY")
            .call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE);
        assertEquals("dialog, enchantment", inspect(paper("b.Boot", "", main(), reflective), Op.LOAD).get(Feature.REGISTRY).evidence());
        var unnamed = Cls.of("b.Boot").call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE);
        assertEquals("b.Boot", inspect(paper("b.Boot", "", main(), unnamed), Op.LOAD).get(Feature.REGISTRY).evidence());
    }

    @Test
    void onlyWhatTheBootstrapperCanReachCountsForRegistriesAndTags() throws IOException {
        var viaCall = paper("b.Boot", "", main(), Cls.of("b.Boot").call("b.Helper", "go"), composing("b.Helper"));
        assertEquals("enchantment", inspect(viaCall, Op.LOAD).get(Feature.REGISTRY).evidence());
        var viaLambda = paper("b.Boot", "", main(), Cls.of("b.Boot").lambdaTo("b.Helper", "go"), composing("b.Helper"));
        assertTrue(inspect(viaLambda, Op.LOAD).containsKey(Feature.REGISTRY));
        var viaHandle = paper("b.Boot", "", main(), Cls.of("b.Boot").methodHandle("b.Helper", "go"), composing("b.Helper"));
        assertTrue(inspect(viaHandle, Op.LOAD).containsKey(Feature.REGISTRY));
        var viaString = paper("b.Boot", "", main(), Cls.of("b.Boot").string("b.Helper"), composing("b.Helper"));
        assertTrue(inspect(viaString, Op.LOAD).containsKey(Feature.REGISTRY));
        var inherited = paper("b.Boot", "", main(), Cls.of("b.Boot").extending("b.Base"), composing("b.Base"));
        assertTrue(inspect(inherited, Op.LOAD).containsKey(Feature.REGISTRY));
        var viaTwoHops = paper("b.Boot", "", main(), Cls.of("b.Boot").construct("b.One"), Cls.of("b.One").call("b.Two", "go"), composing("b.Two"));
        assertTrue(inspect(viaTwoHops, Op.LOAD).containsKey(Feature.REGISTRY));
        var unreachable = paper("b.Boot", "", main().construct("b.Helper"), Cls.of("b.Boot"), composing("b.Helper"));
        assertFalse(inspect(unreachable, Op.LOAD).containsKey(Feature.REGISTRY), "only the main class reaches it");
        assertFalse(inspect(yml("", main().construct("b.Helper"), composing("b.Helper")), Op.LOAD).containsKey(Feature.REGISTRY));
        var tagsOnlyInMain = paper("b.Boot", "", main().field(Jars.LIFECYCLE, "TAGS", "java.lang.Object"), Cls.of("b.Boot"));
        assertFalse(inspect(tagsOnlyInMain, Op.LOAD).containsKey(Feature.TAGS));
    }

    @Test
    void aShadedLibraryThatNothingReachesCountsOnlyForNativesNettyAndJdbc() throws IOException {
        var shaded = Cls.of("shaded.lib.Util").field(Jars.REGISTRY_EVENTS, "ENCHANTMENT", Jars.PROVIDER)
            .call(Jars.PROVIDER, "compose", COMPOSE, Kind.INTERFACE).field(Jars.LIFECYCLE, "TAGS", "java.lang.Object")
            .field(Jars.LIFECYCLE, "COMMANDS", "java.lang.Object").call("org.bukkit.Bukkit", "addRecipe", "(Lorg/bukkit/inventory/Recipe;)Z", Kind.STATIC)
            .call("java.lang.Thread", "<init>", "()V", Kind.SPECIAL).call("java.lang.System", "loadLibrary", "(Ljava/lang/String;)V", Kind.STATIC)
            .call("io.netty.channel.ChannelPipeline", "addLast", "([Lio/netty/channel/ChannelHandler;)Lio/netty/channel/ChannelPipeline;", Kind.INTERFACE)
            .call("java.sql.DriverManager", "registerDriver", "(Ljava/sql/Driver;)V", Kind.STATIC);
        var found = inspect(paper("b.Boot", "", main(), Cls.of("b.Boot"), shaded), Op.LOAD);
        assertEquals(List.of(Feature.NATIVE_CODE, Feature.NETTY_HANDLER, Feature.JDBC_DRIVER).stream().sorted().toList(),
            found.keySet().stream().sorted().toList());
        assertEquals("shaded.lib.Util", found.get(Feature.NETTY_HANDLER).evidence());
    }

    @Test
    void libraryLoaderOpenClassLoaderAndPluginLoaders() throws IOException {
        var paper = inspect(paper(null, "loader: a.Loader\nhas-open-classloader: true\n", main(), Cls.of("a.Loader")), Op.LOAD);
        assertEquals("loader a.Loader", paper.get(Feature.LIBRARY_LOADER).evidence());
        assertEquals("has-open-classloader", paper.get(Feature.OPEN_CLASSLOADER).evidence());
        var libraries = inspect(yml("libraries:\n  - org.x:y:1.0\n  - org.a:b:2.0\n", main()), Op.LOAD);
        assertEquals("libraries org.a:b:2.0, libraries org.x:y:1.0", libraries.get(Feature.LIBRARY_LOADER).evidence());
        assertFalse(libraries.containsKey(Feature.OPEN_CLASSLOADER));
        assertTrue(inspect(yml("paper-plugin-loader: a.Loader\n", main(), Cls.of("a.Loader")), Op.LOAD).containsKey(Feature.LIBRARY_LOADER));
    }

    @Test
    void nativesJdbcShutdownHooksAndThreadsAnywhereInTheJar() throws IOException {
        var entries = yml("", main().call("java.lang.Runtime", "addShutdownHook", "(Ljava/lang/Thread;)V", Kind.VIRTUAL)
            .call("java.util.concurrent.Executors", "newFixedThreadPool", "(I)Ljava/util/concurrent/ExecutorService;", Kind.STATIC)
            .call("java.util.concurrent.ForkJoinPool", "<init>", "()V", Kind.SPECIAL)
            .call("java.lang.Thread", "ofVirtual", "()Ljava/lang/Thread$Builder$OfVirtual;", Kind.STATIC)
            .call("java.sql.DriverManager", "registerDriver", "(Ljava/sql/Driver;)V", Kind.STATIC)
            .call("java.lang.System", "load", "(Ljava/lang/String;)V", Kind.STATIC)
            .call("io.netty.channel.ChannelPipeline", "addBefore", "(Ljava/lang/String;Ljava/lang/String;Lio/netty/channel/ChannelHandler;)"
                + "Lio/netty/channel/ChannelPipeline;", Kind.INTERFACE),
            Cls.of("a.Ffi").call("java.lang.foreign.Linker", "nativeLinker", "()Ljava/lang/foreign/Linker;", Kind.STATIC));
        entries.put("native/libx.so", new byte[] {1});
        entries.put("native/x.dll", new byte[] {1});
        entries.put("META-INF/services/java.sql.Driver", Jars.text("x.Driver\n"));
        var found = inspect(entries, Op.LOAD);
        assertEquals("a.Main", found.get(Feature.OWN_THREADS).evidence());
        assertEquals("a.Main", found.get(Feature.SHUTDOWN_HOOK).evidence());
        assertEquals("META-INF/services/java.sql.Driver, a.Main", found.get(Feature.JDBC_DRIVER).evidence());
        assertEquals("a.Ffi, a.Main, native/libx.so (+1 more)", found.get(Feature.NATIVE_CODE).evidence());
        assertEquals("a.Main", found.get(Feature.NETTY_HANDLER).evidence());
        assertTrue(found.values().stream().allMatch(f -> f.plugin().name().equals("P")));
        assertFalse(found.containsKey(Feature.WORLD_GENERATOR), "world generators are a live check");
    }

    @Test
    void evidenceIsSortedAndShowsAtMostThreePlaces() throws IOException {
        var threads = new LinkedHashMap<String, byte[]>(yml("", main().construct("a.T1").construct("a.T2").construct("a.T3").construct("a.T4").construct("a.T5")));
        for (var name : List.of("a.T5", "a.T2", "a.T4", "a.T1", "a.T3")) {
            threads.put(Jars.entry(name), Cls.of(name).call("java.lang.Thread", "start", "()V", Kind.VIRTUAL).bytes());
        }
        assertEquals("a.T1, a.T2, a.T3 (+2 more)", inspect(threads, Op.LOAD).get(Feature.OWN_THREADS).evidence());
    }
}
