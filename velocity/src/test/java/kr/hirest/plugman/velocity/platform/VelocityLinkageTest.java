package kr.hirest.plugman.velocity.platform;

import kr.hirest.plugman.core.model.MessageKey;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginInfo;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.core.model.Reason;
import kr.hirest.plugman.velocity.internals.PluginHandles;
import kr.hirest.plugman.velocity.internals.VelocityInternals;
import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Linkage on real {@code PluginClassLoader}s with generated jars (skipped without the proxy jar). */
class VelocityLinkageTest {
    private static PluginHandles plugins;

    @TempDir
    Path dir;

    private final List<URLClassLoader> loaders = new ArrayList<>();
    private final ClassIndex index = new ClassIndex();
    private final List<Throwable> failures = new ArrayList<>();
    private VelocityTasks tasks;
    private Fakes.Manager manager;
    private PluginInfo lib;
    private PluginInfo user;
    private PluginInfo shade;

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
        plugins = VelocityInternals.resolve(ProxyJar.loader()).plugins();
    }

    @BeforeEach
    void plugins() throws Exception {
        tasks = new VelocityTasks(failures::add);
        var libJar = TestJars.plugin(dir, "lib.jar", "lib", "lib.Thing", entries("lib.Thing", "lib.ByName", "lib.Loose", "lib.Unused"));
        var userJar = TestJars.plugin(dir, "user.jar", "user", "user.User", Map.of(TestJars.entry("user.User"), TestJars.user("user.User", "lib.Thing", "lib.ByName")));
        var shadeJar = TestJars.plugin(dir, "shade.jar", "shade", "shade.Shaded", Map.of(
            TestJars.entry("shade.Shaded"), TestJars.user("shade.Shaded", "lib.Thing", null), TestJars.entry("lib.Thing"), TestJars.empty("lib.Thing")));
        // the loaders look at each other in this order: lib first, so that user resolves lib.Thing there
        var libLoader = loader(libJar, "lib");
        var userLoader = loader(userJar, "user");
        var shadeLoader = loader(shadeJar, "shade");
        var libInstance = libLoader.loadClass("lib.Thing").getConstructor().newInstance();
        var userInstance = userLoader.loadClass("user.User").getConstructor().newInstance();
        var shadeInstance = shadeLoader.loadClass("shade.Shaded").getConstructor().newInstance();
        userLoader.loadClass("user.User").getMethod("run").invoke(null);
        shadeLoader.loadClass("shade.Shaded").getMethod("run").invoke(null);
        userLoader.loadClass("lib.Loose");
        manager = new Fakes.Manager(new Fakes.Container("lib", libInstance), new Fakes.Container("user", userInstance),
            new Fakes.Container("shade", shadeInstance), new Fakes.Container("velocity", new Object()));
        lib = info("lib", PluginState.ENABLED);
        user = info("user", PluginState.ENABLED);
        shade = info("shade", PluginState.ENABLED);
        index.capture(new PluginId("lib"), libLoader);
        index.capture(new PluginId("user"), userLoader);
        index.capture(new PluginId("shade"), shadeLoader);
    }

    @AfterEach
    void close() throws Exception {
        for (var loader : loaders) loader.close();
        tasks.close(Duration.ofSeconds(2));
        assertEquals(List.of(), failures);
    }

    private URLClassLoader loader(Path jar, String id) throws Exception {
        var type = ProxyJar.type("plugin.PluginClassLoader");
        var loader = (URLClassLoader) type.getConstructor(URL[].class).newInstance((Object) new URL[] {jar.toUri().toURL()});
        type.getMethod("addToClassloaders").invoke(loader);
        loaders.add(loader);
        return loader;
    }

    private static Map<String, byte[]> entries(String... classes) {
        var map = new LinkedHashMap<String, byte[]>();
        for (var c : classes) map.put(TestJars.entry(c), TestJars.empty(c));
        return map;
    }

    private static PluginInfo info(String id, PluginState state) {
        return new PluginInfo(new PluginId(id), "1", PluginKind.VELOCITY, state, false, List.of(), "", Path.of(id + ".jar"), Set.of(), Set.of(),
            Set.of(), Set.of(), List.of());
    }

    private VelocityLinkage linkage() {
        return new VelocityLinkage(manager, plugins, index, tasks);
    }

    @Test
    void findsTheSymbolicUseAndTheClassForNameUseAndNothingElse() throws Exception {
        var report = linkage().users(lib, dir.resolve("lib.jar"), List.of(lib, user, shade)).get(60, TimeUnit.SECONDS);
        assertEquals(Set.of(new PluginId("user")), report.users().keySet());
        var link = report.users().get(new PluginId("user"));
        assertTrue(link.exact());
        // lib.Loose was asked of the loader by loadClass only: that is the documented blind spot, and lib.Unused was never touched
        assertEquals("lib.Thing, lib.ByName", link.evidence());
    }

    @Test
    void aShadedCopyWithTheSameNameIsNotAUserAndIsReportedAsARisk() throws Exception {
        var report = linkage().users(lib, dir.resolve("lib.jar"), List.of(shade)).get(60, TimeUnit.SECONDS);
        assertEquals(Set.of(), report.users().keySet());
        assertEquals(List.of(Reason.of(MessageKey.RISK_SHARED_CLASSES, "lib", "shade")), report.risks());
    }

    @Test
    void theLinkIsReportedFromTheSideOfTheUserOnly() throws Exception {
        var report = linkage().users(user, dir.resolve("user.jar"), List.of(lib, shade)).get(60, TimeUnit.SECONDS);
        assertEquals(Set.of(), report.users().keySet());
        assertEquals(List.of(), report.risks());
    }

    @Test
    void scanningChangesNothingAboutWhatIsLoaded() throws Exception {
        var before = plugins.findLoadedClass(loaders.get(1), "lib.Loose");
        linkage().users(lib, dir.resolve("lib.jar"), List.of(user)).get(60, TimeUnit.SECONDS);
        assertEquals(before, plugins.findLoadedClass(loaders.get(1), "lib.Loose"));
        assertEquals(null, plugins.findLoadedClass(loaders.get(1), "lib.Unused"));
    }

    @Test
    void disabledCandidatesAndTheProxyItselfAreSkipped() throws Exception {
        var report = linkage().users(lib, dir.resolve("lib.jar"), List.of(info("user", PluginState.DISABLED), info("velocity", PluginState.ENABLED)))
            .get(60, TimeUnit.SECONDS);
        assertEquals(Set.of(), report.users().keySet());
    }

    @Test
    void aTargetThatIsNotLoadedHasNoUsers() throws Exception {
        var report = linkage().users(info("gone", PluginState.DISABLED), dir.resolve("gone.jar"), List.of(user)).get(60, TimeUnit.SECONDS);
        assertEquals(Set.of(), report.users().keySet());
    }

    @Test
    void withoutACapturedIndexTheRunningJarIsRead() throws Exception {
        index.drop(new PluginId("lib"));
        var report = linkage().users(lib, dir.resolve("lib.jar"), List.of(user)).get(60, TimeUnit.SECONDS);
        assertEquals("lib.Thing, lib.ByName", report.users().get(new PluginId("user")).evidence());
        var failed = linkage().users(lib, dir.resolve("missing.jar"), List.of(user));
        assertInstanceOf(java.io.IOException.class, assertThrows(ExecutionException.class, () -> failed.get(60, TimeUnit.SECONDS)).getCause());
    }

    @Test
    void theClassIndexIsCapturedForEveryPluginLoadedByAPluginLoader() {
        var fresh = new ClassIndex();
        var errors = new ArrayList<Throwable>();
        var check = new kr.hirest.plugman.core.platform.SelfCheck(true, List.of(), List.of(), "4.3.1");
        var opened = new kr.hirest.plugman.velocity.internals.InternalsGate.Opened(check,
            java.util.Optional.of(VelocityInternals.resolve(ProxyJar.loader())));
        ClassIndexCapture.run(manager, opened, fresh, errors::add);
        assertEquals(List.of(), errors);
        assertEquals(List.of("lib.Thing", "lib.ByName", "lib.Loose", "lib.Unused"), fresh.names(new PluginId("lib")));
        assertEquals(List.of("user.User"), fresh.names(new PluginId("user")));
        assertTrue(fresh.has(new PluginId("shade")));
        assertTrue(!fresh.has(new PluginId("velocity")), "the virtual velocity plugin has no plugin class loader");
        var shut = new ClassIndex();
        ClassIndexCapture.run(manager, new kr.hirest.plugman.velocity.internals.InternalsGate.Opened(check, java.util.Optional.empty()), shut, errors::add);
        assertEquals(List.of(), errors);
        assertTrue(!shut.has(new PluginId("lib")), "nothing is captured after a failed check");
    }
}
