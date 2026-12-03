package kr.hirest.plugman.velocity.internals;

import kr.hirest.plugman.velocity.testkit.Fakes;
import kr.hirest.plugman.velocity.testkit.ProxyJar;
import kr.hirest.plugman.velocity.testkit.TestJars;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The shipped list and {@link VelocityInternals} against the real 4.3.1 proxy classes (skipped without the proxy jar). */
class ProxyListTest {
    private static final ClassLoader PROXY = ProxyJar.loader();
    private static final String MANAGER = ProxyJar.P + "plugin.VelocityPluginManager";
    private static final String LOADER = ProxyJar.P + "plugin.PluginClassLoader";

    @BeforeAll
    static void proxyJar() {
        ProxyJar.require();
    }

    @Test
    void listHasNoDuplicateLinesAndBothSections() {
        var list = MemberList.standard();
        assertTrue(list.size() > 80, "size " + list.size());
        assertEquals(list.size(), list.stream().distinct().count());
        assertTrue(list.stream().anyMatch(Member::required));
        assertTrue(list.stream().anyMatch(m -> !m.required()));
    }

    @Test
    void everyMemberOfTheListIsPresentInTheProxy() {
        var result = VelocitySelfCheck.run(PROXY, MemberList.standard(), "4.3.1");
        assertEquals(List.of(), result.missingRequired());
        assertEquals(List.of(), result.missingOptional());
        assertTrue(result.ok());
    }

    @Test
    void internalsHoldExactlyTheMembersOfTheList() {
        var internals = VelocityInternals.resolve(PROXY);
        Map<String, Boolean> expected = MemberList.standard().stream().filter(m -> m.kind() != Member.Kind.CLASS)
            .collect(Collectors.toMap(Member::key, Member::required, (a, b) -> {
                assertEquals(a, b);
                return a;
            }, LinkedHashMap::new));
        var actual = internals.handleKeys();
        assertEquals(Set.of(), difference(expected.keySet(), actual.keySet()), "in the list, but no handle");
        assertEquals(Set.of(), difference(actual.keySet(), expected.keySet()), "a handle, but not in the list");
        var flags = new TreeSet<String>();
        expected.forEach((key, required) -> {
            if (!required.equals(actual.get(key))) flags.add(key + (required ? " is required in the list" : " is optional in the list"));
        });
        assertEquals(Set.of(), flags, "required flags differ");
        assertEquals(Set.of(), internals.absentOptional());
    }

    private static Set<String> difference(Set<String> a, Set<String> b) {
        var rest = new TreeSet<>(a);
        rest.removeAll(b);
        return rest;
    }

    @Test
    void wrongListsAgainstTheProxyAreReportedPrecisely() {
        var list = MemberList.parse("@required\n"
            + "field " + MANAGER + " pluginInstances Set\n"
            + "method " + MANAGER + " registerPlugin (PluginContainer) boolean\n"
            + "method " + MANAGER + " registerPlugin (PluginDescription) void\n"
            + "setter " + MANAGER + " nothing Map\n"
            + "ctor " + ProxyJar.P + "plugin.loader.java.JavaPluginLoader (ProxyServer)\n"
            + "class " + ProxyJar.P + "plugin.Renamed\n");
        var result = VelocitySelfCheck.run(PROXY, list, "4.3.1");
        assertEquals(List.of(
            MANAGER + "#pluginInstances: type is Map, expected Set",
            MANAGER + "#registerPlugin(PluginContainer): returns void, expected boolean",
            MANAGER + "#registerPlugin(PluginDescription): method missing, found [(PluginContainer)]",
            MANAGER + "#nothing=: field missing",
            ProxyJar.P + "plugin.loader.java.JavaPluginLoader#<init>(ProxyServer): constructor missing, found [(ProxyServer,Path)]",
            ProxyJar.P + "plugin.Renamed: class missing"
        ), result.missingRequired());
    }

    @Test
    void gateNeverResolvesWhenTheCheckFailed() {
        var failed = VelocitySelfCheck.run(PROXY, MemberList.parse("@required\nclass " + ProxyJar.P + "plugin.Renamed"), "4.3.1");
        var opened = InternalsGate.open(failed, null, PROXY);
        assertEquals(failed, opened.selfCheck());
        assertTrue(opened.internals().isEmpty());
    }

    // ---- live part ----

    @Test
    void loadersMustContainThePluginsOwnClassLoader(@TempDir Path dir) throws Exception {
        var pcl = ProxyJar.type("plugin.PluginClassLoader");
        var jar = TestJars.jar(dir.resolve("a.jar"), Map.of("a/A.class", TestJars.empty("a.A")));
        try (var own = (URLClassLoader) pcl.getConstructor(URL[].class).newInstance((Object) new URL[] {jar.toUri().toURL()})) {
            assertEquals("functional: " + LOADER + "#loaders does not contain the class loader of PlugManX", LiveChecks.loaders(PROXY, own).orElseThrow());
            pcl.getMethod("addToClassloaders").invoke(own);
            assertTrue(LiveChecks.loaders(PROXY, own).isEmpty());
        }
        var plain = new URLClassLoader(new URL[0], PROXY);
        assertEquals("functional: PlugManX is loaded by java.net.URLClassLoader, expected " + LOADER, LiveChecks.loaders(PROXY, plain).orElseThrow());
    }

    @Test
    void theVirtualVelocityPluginMustHaveAnExecutor() {
        var with = new Fakes.Manager(new Fakes.Container(new Fakes.Description("velocity"), new Object(), Executors.newSingleThreadExecutor()));
        assertTrue(LiveChecks.velocityExecutor(Fakes.server("4.3.1", with, null)).isEmpty());
        var without = new Fakes.Manager(new Fakes.Container("velocity", new Object()));
        assertEquals("functional: getPlugin(\"velocity\") has no executor", LiveChecks.velocityExecutor(Fakes.server("4.3.1", without, null)).orElseThrow());
        assertEquals("functional: getPlugin(\"velocity\") is empty", LiveChecks.velocityExecutor(Fakes.server("4.3.1", new Fakes.Manager(), null)).orElseThrow());
    }

    @Test
    void staticHandlesWorkAndTheVirtualPluginIsThere() {
        var plugins = VelocityInternals.resolve(PROXY).plugins();
        assertNotNull(plugins.virtualPlugin());
        assertNotNull(plugins.loaders());
    }
}
