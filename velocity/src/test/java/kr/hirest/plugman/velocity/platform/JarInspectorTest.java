package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.Op;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The inspector on generated jars: descriptor, class version and every feature of the matrix. */
class JarInspectorTest {
    private static final String EVENTS = "com.velocitypowered.api.event.";
    private static final String LOGIN = EVENTS + "connection.LoginEvent";
    private static final String CONTINUATION = EVENTS + "Continuation";
    private static final String EVENT_TASK = EVENTS + "EventTask";
    private static final PluginId ID = new PluginId("my-plugin");

    private final VelocityJarInspector inspector = new VelocityJarInspector();

    @TempDir
    Path dir;

    private Map<Feature, FeatureFinding> inspect(Map<String, byte[]> classes) throws IOException {
        var jar = TestJars.plugin(dir, "p.jar", "my-plugin", "a.Main", withMain(classes));
        return inspector.inspect(jar, Op.RELOAD, Optional.empty()).stream().collect(Collectors.toMap(FeatureFinding::feature, f -> f));
    }

    private static Map<String, byte[]> withMain(Map<String, byte[]> classes) {
        var all = new LinkedHashMap<String, byte[]>();
        all.put("a/Main.class", TestJars.empty("a.Main"));
        all.putAll(classes);
        return all;
    }

    private static Map<String, byte[]> classes(Object... pairs) {
        var map = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < pairs.length; i += 2) map.put(TestJars.entry((String) pairs[i]), (byte[]) pairs[i + 1]);
        return map;
    }

    // ---- descriptor ----

    @Test
    void descriptorReadsIdVersionDependenciesProvidesAndClassVersion() throws IOException {
        var json = """
            {"id":"my-plugin","name":"My","version":"2.1","main":"a.Main",
             "dependencies":[{"id":"lib"},{"id":"soft","optional":true}],"provides":["alias"]}""";
        var jar = TestJars.jar(dir.resolve("d.jar"), Map.of("velocity-plugin.json", json.getBytes(StandardCharsets.UTF_8),
            "a/Main.class", TestJars.empty("a.Main")));
        var d = inspector.descriptor(jar);
        assertEquals(ID, d.id());
        assertEquals("2.1", d.version());
        assertEquals(PluginKind.VELOCITY, d.kind());
        assertEquals(Set.of(new PluginId("lib")), d.required());
        assertEquals(Set.of(new PluginId("soft")), d.optional());
        assertEquals(Set.of(), d.loadBefore());
        assertEquals(Set.of("alias"), d.provides());
        assertEquals("a.Main", d.mainClass());
        assertEquals(Runtime.version().feature() + 44, d.classVersion());
    }

    @Test
    void aDescriptorWithoutAVersionGetsTheUnknownVersion() throws IOException {
        var jar = TestJars.jar(dir.resolve("v.jar"), Map.of("velocity-plugin.json", "{\"id\":\"x\",\"main\":\"a.Main\"}".getBytes(StandardCharsets.UTF_8),
            "a/Main.class", TestJars.empty("a.Main")));
        assertEquals(PluginInfos.UNKNOWN_VERSION, inspector.descriptor(jar).version());
    }

    @Test
    void descriptorProblemsAreNamedPrecisely() throws IOException {
        var text = Map.of(
            "no descriptor", Map.<String, byte[]>of("a/Main.class", TestJars.empty("a.Main")),
            "broken json", Map.of("velocity-plugin.json", "{id".getBytes(StandardCharsets.UTF_8)),
            "bad id", Map.of("velocity-plugin.json", "{\"id\":\"Bad Id\",\"main\":\"a.Main\"}".getBytes(StandardCharsets.UTF_8)),
            "no main", Map.of("velocity-plugin.json", "{\"id\":\"x\"}".getBytes(StandardCharsets.UTF_8)),
            "main not in jar", Map.of("velocity-plugin.json", "{\"id\":\"x\",\"main\":\"a.Missing\"}".getBytes(StandardCharsets.UTF_8)),
            "main not a class", Map.of("velocity-plugin.json", "{\"id\":\"x\",\"main\":\"a.Main\"}".getBytes(StandardCharsets.UTF_8), "a/Main.class", new byte[] {1, 2, 3}));
        var expected = Map.of(
            "no descriptor", "has no velocity-plugin.json, it is not a Velocity plugin",
            "broken json", "velocity-plugin.json of e.jar cannot be read",
            "bad id", "velocity-plugin.json: id 'Bad Id' does not match",
            "no main", "velocity-plugin.json: main is missing",
            "main not in jar", "the main class a.Missing is not in the jar",
            "main not a class", "the main class a.Main is not a class file");
        for (var entry : text.entrySet()) {
            var jar = TestJars.jar(dir.resolve("e.jar"), entry.getValue());
            var e = assertThrows(IOException.class, () -> inspector.descriptor(jar), entry.getKey());
            assertTrue(e.getMessage().contains(expected.get(entry.getKey())), entry.getKey() + ": " + e.getMessage());
        }
        assertThrows(IOException.class, () -> inspector.descriptor(dir.resolve("none.jar")));
    }

    // ---- features ----

    @Test
    void everyFeatureIsFoundWithItsSupportAndThePluginOfTheDescriptor() throws IOException {
        var found = inspect(classes(
            "a.Threads", TestJars.calling("a.Threads", "java.lang.Thread", "start"),
            "a.Hook", TestJars.calling("a.Hook", "java.lang.Runtime", "addShutdownHook"),
            "a.Drv", TestJars.implementing("a.Drv", "java.sql.Driver"),
            "a.Net", TestJars.calling("a.Net", "io.netty.channel.ChannelPipeline", "addLast"),
            "a.Pkt", TestJars.calling("a.Pkt", "com.velocitypowered.proxy.protocol.StateRegistry", "x"),
            "a.Perm", TestJars.calling("a.Perm", EVENTS + "permission.PermissionsSetupEvent", "setProvider"),
            "a.Adapter", TestJars.calling("a.Adapter", "com.velocitypowered.proxy.event.VelocityEventManager", "registerHandlerAdapter"),
            "a.Login", TestJars.listener("a.Login", LOGIN, CONTINUATION, "void", true),
            "a.Native", TestJars.calling("a.Native", "java.lang.System", "loadLibrary")));
        var expected = Map.of(
            Feature.OWN_THREADS, Support.WORKS, Feature.SHUTDOWN_HOOK, Support.WORKS, Feature.JDBC_DRIVER, Support.WORKS,
            Feature.NETTY_HANDLER, Support.FORCE_ONLY, Feature.PACKET_REGISTRY, Support.FORCE_ONLY,
            Feature.PERMISSION_PROVIDER, Support.WORKS, Feature.HANDLER_ADAPTER, Support.WORKS, Feature.LOGIN_PATH, Support.WORKS,
            Feature.NATIVE_CODE, Support.WORKS);
        assertEquals(expected.keySet(), found.keySet());
        expected.forEach((feature, support) -> {
            assertEquals(support, found.get(feature).support(), feature.toString());
            assertEquals(ID, found.get(feature).plugin(), feature.toString());
        });
        assertEquals("a.Threads", found.get(Feature.OWN_THREADS).evidence());
        assertEquals("a.Login#handler(LoginEvent)", found.get(Feature.LOGIN_PATH).evidence());
    }

    @Test
    void aPacketRegistryThatIsNamedInATextNeedsForce() throws IOException {
        var found = inspect(classes("a.Reflective", naming("a.Reflective", "com.velocitypowered.proxy.protocol.StateRegistry$PacketRegistry")));
        assertEquals(Support.FORCE_ONLY, found.get(Feature.PACKET_REGISTRY).support());
        assertTrue(inspect(classes("a.Other", naming("a.Other", "com.velocitypowered.proxy.Other"))).isEmpty());
    }

    private static byte[] naming(String type, String text) {
        return ClassFile.of().build(ClassDesc.of(type), builder -> builder.withMethodBody("m", ConstantDescs.MTD_void, ClassFile.ACC_STATIC,
            code -> code.ldc(code.constantPool().stringEntry(text)).pop().return_()));
    }

    @Test
    void aJarWithoutFeaturesHasNoFindings() throws IOException {
        assertEquals(Map.of(), inspect(classes("a.Plain", TestJars.empty("a.Plain"))));
    }

    @Test
    void loginPathNeedsSubscribeALoginEventAndAContinuationOrEventTask() throws IOException {
        var found = inspect(classes(
            "a.NoSubscribe", TestJars.listener("a.NoSubscribe", LOGIN, CONTINUATION, "void", false),
            "a.ChatEvent", TestJars.listener("a.ChatEvent", EVENTS + "player.PlayerChatEvent", CONTINUATION, "void", true),
            "a.Plain", TestJars.listener("a.Plain", LOGIN, null, "void", true)));
        assertFalse(found.containsKey(Feature.LOGIN_PATH), found.toString());
        var task = inspect(classes("a.Task", TestJars.listener("a.Task", EVENTS + "connection.PostLoginEvent", null, EVENT_TASK, true)));
        assertEquals("a.Task#handler(PostLoginEvent)", task.get(Feature.LOGIN_PATH).evidence());
    }

    @Test
    void evidenceNamesThreePlacesAndCountsTheRest() throws IOException {
        var map = new LinkedHashMap<String, byte[]>();
        for (var i = 0; i < 5; i++) map.put(TestJars.entry("a.T" + i), TestJars.calling("a.T" + i, "java.lang.Thread", "start"));
        assertEquals("a.T0, a.T1, a.T2 (+2 more)", inspect(map).get(Feature.OWN_THREADS).evidence());
    }

    @Test
    void aDriverServiceEntryIsAJdbcDriver() throws IOException {
        var found = inspect(Map.of("META-INF/services/java.sql.Driver", "x.Driver".getBytes(StandardCharsets.UTF_8)));
        assertEquals("META-INF/services/java.sql.Driver", found.get(Feature.JDBC_DRIVER).evidence());
    }

    @Test
    void classesUnderMetaInfAreNotRead() throws IOException {
        var found = inspect(Map.of("META-INF/versions/21/a/T.class", TestJars.calling("a.T", "java.lang.Thread", "start")));
        assertEquals(Map.of(), found);
    }

    @Test
    void aClassThatCannotBeReadFailsTheInspection() throws IOException {
        var jar = TestJars.plugin(dir, "bad.jar", "my-plugin", "a.Main", withMain(Map.of("a/Bad.class", new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8})));
        var e = assertThrows(IOException.class, () -> inspector.inspect(jar, Op.LOAD, Optional.empty()));
        assertTrue(e.getMessage().startsWith("the class a/Bad.class of bad.jar cannot be read"), e.getMessage());
    }

    @Test
    void nativeLibrariesAreReportedAsWorksSoThePlannerOnlyNamesARisk() throws IOException {
        var byCall = inspect(classes("a.Load", TestJars.calling("a.Load", "java.lang.Runtime", "loadLibrary")));
        assertEquals(Support.WORKS, byCall.get(Feature.NATIVE_CODE).support());
        assertEquals("a.Load", byCall.get(Feature.NATIVE_CODE).evidence());
        var files = new LinkedHashMap<String, byte[]>();
        files.put("natives/linux/libx.so", new byte[] {1});
        files.put("natives/win/x.dll", new byte[] {1});
        files.put("notes/readme.txt", new byte[] {1});
        var byFile = inspect(files);
        assertEquals(Support.WORKS, byFile.get(Feature.NATIVE_CODE).support());
        assertEquals("natives/linux/libx.so, natives/win/x.dll", byFile.get(Feature.NATIVE_CODE).evidence());
    }

    private static kr.hirest.plugman.core.model.PluginInfo running(Path jar) {
        return new kr.hirest.plugman.core.model.PluginInfo(new PluginId("x"), "1.0", kr.hirest.plugman.core.model.PluginKind.VELOCITY,
            kr.hirest.plugman.core.model.PluginState.ENABLED, false, List.of(), "", jar, java.util.Set.of(), java.util.Set.of(), java.util.Set.of(),
            java.util.Set.of(), List.of());
    }

    @Test
    void anUnreadableJarOfARunningPluginMeansNoFindingsWhenItOnlyGoesDown(@TempDir Path at) throws Exception {
        var torn = java.nio.file.Files.writeString(at.resolve("torn.jar"), "half a jar");
        var bad = TestJars.plugin(at, "bad.jar", "x", "a.A", Map.of("a/A.class", new byte[] {1, 2, 3}));
        var inspector = new VelocityJarInspector();
        for (var jar : List.of(at.resolve("gone.jar"), torn, bad)) {
            for (var op : List.of(Op.UNLOAD, Op.DISABLE)) {
                assertEquals(List.of(), inspector.inspect(jar, op, Optional.of(running(jar))), op + " " + jar);
                assertThrows(java.io.IOException.class, () -> inspector.inspect(jar, op, Optional.empty()));
            }
            assertThrows(java.io.IOException.class, () -> inspector.inspect(jar, Op.RELOAD, Optional.of(running(jar))));
        }
    }

    @Test
    void theFindingsOfAReadableJarStayWhenItGoesDown(@TempDir Path at) throws Exception {
        var jar = TestJars.plugin(at, "drv.jar", "x", "a.A", Map.of("a/A.class", TestJars.empty("a.A"), "META-INF/services/java.sql.Driver", new byte[0]));
        assertEquals(1, new VelocityJarInspector().inspect(jar, Op.UNLOAD, Optional.of(running(jar))).size());
    }
}
