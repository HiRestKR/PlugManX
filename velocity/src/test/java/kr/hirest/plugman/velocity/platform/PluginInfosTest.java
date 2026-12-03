package kr.hirest.plugman.velocity.platform;

import com.velocitypowered.api.plugin.meta.PluginDependency;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.PluginKind;
import kr.hirest.plugman.core.model.PluginState;
import kr.hirest.plugman.velocity.testkit.Fakes;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginInfosTest {
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    private static final Path PROXY = Path.of("velocity.jar");
    private final Object alphaInstance = new Object();

    private Fakes.Manager manager() {
        var alpha = new Fakes.Description("alpha", "2.1", "Alpha plugin", List.of("ann", "bob"),
            List.of(new PluginDependency("beta", null, false), new PluginDependency("gamma", null, true)), List.of("alpha-api"), Path.of("plugins/alpha.jar"));
        return new Fakes.Manager(new Fakes.Container(alpha, alphaInstance, null), new Fakes.Container("beta", new Object()),
            new Fakes.Container(new Fakes.Description("velocity"), new Object(), null));
    }

    private PluginInfos infos(Set<String> ignored) {
        var owners = new LinkedHashMap<String, Object>();
        owners.put("zeta", alphaInstance);
        owners.put("alpha", alphaInstance);
        owners.put("orphan", null);
        return new PluginInfos(manager(), Fakes.commands(owners), () -> ignored, PROXY, START);
    }

    @Test
    void describesALoadedPluginWithItsCommandsSorted() {
        var info = infos(Set.of()).find(new PluginId("ALPHA")).orElseThrow();
        assertEquals(new PluginId("alpha"), info.id());
        assertEquals("2.1", info.version());
        assertEquals(PluginKind.VELOCITY, info.kind());
        assertEquals(PluginState.ENABLED, info.state());
        assertEquals(List.of("ann", "bob"), info.authors());
        assertEquals("Alpha plugin", info.description());
        assertEquals(Path.of("plugins/alpha.jar"), info.jar());
        assertEquals(Set.of(new PluginId("beta")), info.required());
        assertEquals(Set.of(new PluginId("gamma")), info.optional());
        assertEquals(Set.of(), info.loadBefore());
        assertEquals(Set.of("alpha-api"), info.provides());
        assertEquals(List.of("alpha", "zeta"), info.commands());
        assertFalse(info.isProtected());
    }

    @Test
    void aPluginWithoutVersionOrSourceGetsTheDefaults() {
        var info = infos(Set.of()).find(new PluginId("beta")).orElseThrow();
        assertEquals(PluginInfos.UNKNOWN_VERSION, info.version());
        assertEquals(PROXY, info.jar());
        assertEquals("", info.description());
        assertEquals(List.of(), info.commands());
    }

    @Test
    void protectionIsTheConfigListPlusOwnNames() {
        var infos = infos(Set.of("Beta"));
        assertTrue(infos.isProtected(new PluginId("beta")));
        assertTrue(infos.isProtected(new PluginId("PlugManVelocity")));
        assertTrue(infos.isProtected(new PluginId("velocity")));
        assertFalse(infos.isProtected(new PluginId("alpha")));
        assertTrue(infos.find(new PluginId("velocity")).orElseThrow().isProtected());
        assertTrue(infos.find(new PluginId("beta")).orElseThrow().isProtected());
    }

    @Test
    void aDisabledEntryIsRememberedAsStringsAndListedLast() {
        var infos = infos(Set.of());
        var gone = new kr.hirest.plugman.core.model.PluginInfo(new PluginId("delta"), "3", PluginKind.VELOCITY, PluginState.ENABLED, false,
            List.of("dan"), "Delta", Path.of("plugins/delta.jar"), Set.of(new PluginId("alpha")), Set.of(), Set.of(), Set.of("d"), List.of("delta"));
        infos.remember(gone);
        var all = infos.all();
        assertEquals(List.of("alpha", "beta", "velocity", "delta"), all.stream().map(i -> i.id().name()).toList());
        var delta = infos.find(new PluginId("DELTA")).orElseThrow();
        assertEquals(PluginState.DISABLED, delta.state());
        assertEquals("3", delta.version());
        assertEquals(Path.of("plugins/delta.jar"), delta.jar());
        assertEquals(Set.of(new PluginId("alpha")), delta.required());
        assertEquals(List.of("delta"), delta.commands());
        assertTrue(infos.forget(new PluginId("delta")));
        assertFalse(infos.forget(new PluginId("delta")));
        assertTrue(infos.find(new PluginId("delta")).isEmpty());
    }

    @Test
    void aLoadedPluginWinsOverARememberedOneOfTheSameId() {
        var infos = infos(Set.of());
        infos.remember(infos.find(new PluginId("alpha")).orElseThrow());
        var alphas = infos.all().stream().filter(i -> i.id().name().equals("alpha")).toList();
        assertEquals(1, alphas.size());
        assertEquals(PluginState.ENABLED, alphas.getFirst().state());
    }

    @Test
    void anIdThatOnlyAProvidedNameMatchesIsNotFound() {
        assertTrue(infos(Set.of()).find(new PluginId("alpha-api")).isEmpty());
        assertTrue(infos(Set.of()).find(new PluginId("nothing")).isEmpty());
    }

    @Test
    void loadedAtIsTheStartUnlessMarked() {
        var infos = infos(Set.of());
        assertEquals(START, infos.loadedAt(new PluginId("alpha")));
        var later = START.plusSeconds(60);
        infos.markLoaded(new PluginId("alpha"), later);
        assertEquals(later, infos.loadedAt(new PluginId("ALPHA")));
    }
}
