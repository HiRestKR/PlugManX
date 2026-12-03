package kr.hirest.plugman.paper.engine;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import io.papermc.paper.registry.event.RegistryEvents;
import kr.hirest.plugman.core.model.Feature;
import kr.hirest.plugman.core.model.FeatureFinding;
import kr.hirest.plugman.core.model.PluginId;
import kr.hirest.plugman.core.model.Step;
import kr.hirest.plugman.core.model.Support;
import kr.hirest.plugman.paper.lifecycle.EnableWindowListener;
import kr.hirest.plugman.paper.testkit.FakePlugins;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.permissions.Permission;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginActivatorTest {
    private static final List<String> FULL = List.of("plugin Target", "baseline", "commands begin", "register",
        "bootstrapTree", "validate bootstrap", "context bootstrap", "groups", "bootstrapContext", "bootstrap", "features",
        "addToTree", "validate plugin", "context plugin", "groups", "constructor", "list", "commands bootstrap true true", "onLoad",
        "addPermissions [target.own]", "enable", "onEnable", "other enable listeners", "commands plugin true true", "commands apply",
        "serverLoadListeners", "blockFlag");

    @Test
    void theStepsRunInTheOrderOfTheDesign() throws Exception {
        var rig = new LoadRig(true);
        var progress = rig.progress();
        rig.activator().activate(progress, LoadRig.options(false), rig);
        assertEquals(FULL, rig.calls());
        assertTrue(rig.balanced());
        assertSame(rig.instance, progress.plugin());
        assertEquals("displaced-labels", progress.displaced().getFirst().what());
        assertEquals(List.of("name", "dependencies", "marks", "providers", "bootstrap", "features", "tree", "instance", "list", "commands-bootstrap",
            "on-load", "permissions", "enable", "commands-plugin", "precedence", "server-load", "block-flag"), rig.activator().pointNames());
    }

    @Test
    void withoutABootstrapperNothingOfItRuns() throws Exception {
        var rig = new LoadRig(false);
        var progress = rig.progress();
        rig.activator().activate(progress, LoadRig.options(false), rig);
        var expected = new ArrayList<>(FULL);
        expected.removeAll(List.of("bootstrapTree", "validate bootstrap", "context bootstrap", "bootstrapContext", "bootstrap", "features", "commands bootstrap true true"));
        expected.remove("groups");
        assertEquals(expected, rig.calls());
        assertNull(progress.context());
    }

    @Test
    void pluginCodeAndOwnWorkAreTimedApart() throws Exception {
        var rig = new LoadRig(true);
        rig.activator().activate(rig.progress(), LoadRig.options(false), rig);
        var log = rig.log;
        assertEquals(List.of("[LOAD", "bootstrapTree", "validate bootstrap", "context bootstrap", "groups", "bootstrapContext", "[LOAD code", "bootstrap",
            "]LOAD code", "]LOAD"), log.subList(log.indexOf("bootstrapTree") - 1, log.indexOf("features") - 1));
        assertEquals(List.of("[ENABLE", "[ENABLE code", "enable", "onEnable", "]ENABLE code", "other enable listeners", "]ENABLE"),
            log.subList(log.indexOf("enable") - 2, log.indexOf("commands plugin true true") - 1));
        assertEquals(List.of("[LOAD code", "constructor", "]LOAD code"), log.subList(log.indexOf("constructor") - 1, log.indexOf("constructor") + 2));
        assertEquals(List.of("[LOAD code", "onLoad", "]LOAD code"), log.subList(log.indexOf("onLoad") - 1, log.indexOf("onLoad") + 2));
        assertEquals("[COMMANDS", log.get(log.indexOf("commands plugin true true") - 1));
    }

    /** Every line of a full load, as the point that fails there; whatever is thrown, nothing after it runs. */
    @Test
    void aFailureAtAnyLineStopsThereAndLeavesTheProgressToTheEngine() {
        Map<String, String> points = new TreeMap<>(Map.ofEntries(Map.entry("plugin Target", "name"), Map.entry("baseline", "marks"),
            Map.entry("commands begin", "marks"), Map.entry("register", "providers"), Map.entry("bootstrapTree", "bootstrap"),
            Map.entry("validate bootstrap", "bootstrap"), Map.entry("context bootstrap", "bootstrap"), Map.entry("groups", "bootstrap"),
            Map.entry("bootstrapContext", "bootstrap"), Map.entry("bootstrap", "bootstrap"), Map.entry("features", "features"),
            Map.entry("addToTree", "tree"), Map.entry("validate plugin", "tree"), Map.entry("context plugin", "instance"), Map.entry("constructor", "instance"),
            Map.entry("list", "list"), Map.entry("commands bootstrap true true", "commands-bootstrap"), Map.entry("onLoad", "on-load"),
            Map.entry("addPermissions [target.own]", "permissions"), Map.entry("enable", "enable"), Map.entry("onEnable", "enable"),
            Map.entry("commands plugin true true", "commands-plugin"), Map.entry("commands apply", "precedence"),
            Map.entry("other enable listeners", "enable"), Map.entry("serverLoadListeners", "server-load"), Map.entry("blockFlag", "block-flag")));
        assertEquals(Set.copyOf(FULL), points.keySet(), "every line is covered");
        for (var thrown : List.of(new IllegalStateException("boom"), new NoClassDefFoundError("boom"), new OutOfMemoryError("boom"))) {
            points.forEach((line, point) -> {
                var rig = new LoadRig(true);
                rig.failAt = line;
                rig.failure = thrown;
                var progress = rig.progress();
                var failed = assertThrows(LoadFailure.class, () -> rig.activator().activate(progress, LoadRig.options(false), rig), line);
                assertEquals(point, failed.point(), line);
                assertTrue(failed.getMessage().contains("boom"), failed.getMessage());
                assertInstanceOf(PlainCause.class, failed.getCause());
                assertTrue(rig.balanced(), "open scopes after " + line);
                assertEquals(FULL.subList(0, FULL.indexOf(line) + 1), rig.calls());
                assertEquals(!line.equals("plugin Target"), progress.touched(), line);
                assertEquals(FULL.indexOf(line) > FULL.indexOf("bootstrapContext"), progress.context() != null, line);
                assertEquals(FULL.indexOf(line) > FULL.indexOf("constructor"), progress.plugin() != null, line);
                assertEquals(step(point), failed.step());
                assertEquals(1, rig.logger.getHandlers().length, "the capture handler is gone");
                assertTrue(closedWatch(rig), "the enable watch is closed");
            });
        }
    }

    private static Step step(String point) {
        return switch (point) {
            case "enable", "server-load", "block-flag" -> Step.ENABLE;
            case "commands-bootstrap", "commands-plugin", "precedence" -> Step.COMMANDS;
            default -> Step.LOAD;
        };
    }

    private static boolean closedWatch(LoadRig rig) {
        rig.mark.onEnabled(rig.instance, () -> {
        }).close();
        return true;
    }

    @Test
    void theBootstrapContextIsLockedAlsoAfterAFailure() throws Exception {
        for (var failing : List.of(false, true)) {
            var rig = new LoadRig(true);
            if (failing) rig.failAt = "bootstrap";
            try {
                rig.activator().activate(rig.progress(), LoadRig.options(false), rig);
            } catch (LoadFailure expected) {
                assertTrue(failing);
            }
            var field = rig.context().getClass().getDeclaredField("allowsLifecycleRegistration");
            field.setAccessible(true);
            assertFalse(field.getBoolean(rig.context()));
        }
    }

    @Test
    void aTakenNameAndAMissingDependencyTouchNothing() {
        var taken = new LoadRig(true);
        taken.listed.put("Target", FakePlugins.plugin("Target"));
        var progress = taken.progress();
        var failed = assertThrows(LoadFailure.class, () -> taken.activator().activate(progress, LoadRig.options(false), taken));
        assertEquals("failure.name-taken[Target]", failed.getMessage());
        assertEquals(List.of("plugin Target"), taken.calls());
        assertFalse(progress.touched(), "the engine must not clean: the other plugin has the same name");

        var lonely = new LoadRig(true);
        lonely.required = Set.of(new PluginId("Need"));
        var second = lonely.progress();
        failed = assertThrows(LoadFailure.class, () -> lonely.activator().activate(second, LoadRig.options(false), lonely));
        assertEquals("failure.missing-dependency[Target, Need]", failed.getMessage());
        assertFalse(second.touched());
        assertEquals(List.of("plugin Target", "plugin Need"), lonely.calls());
    }

    @Test
    void aProvidedNameMayBeSharedButNotBelongToAnother() throws Exception {
        var clash = new LoadRig(false);
        clash.provides = Set.of("Vault");
        clash.listed.put("Vault", FakePlugins.plugin("vault"));
        var progress = clash.progress();
        var failed = assertThrows(LoadFailure.class, () -> clash.activator().activate(progress, LoadRig.options(false), clash));
        assertEquals("failure.name-taken[Vault]", failed.getMessage());
        assertFalse(progress.touched());
        var shared = new LoadRig(false);
        shared.provides = Set.of("Vault");
        shared.listed.put("Vault", FakePlugins.plugin("AnotherProvider"));
        shared.activator().activate(shared.progress(), LoadRig.options(false), shared);
        assertEquals("blockFlag", shared.calls().getLast());
    }

    @Test
    void whatTheServersTreesMissIsNamedToo() {
        var tree = new LoadRig(false);
        tree.missingInTree = List.of("A", "B");
        var failed = assertThrows(LoadFailure.class, () -> tree.activator().activate(tree.progress(), LoadRig.options(false), tree));
        assertEquals("failure.missing-dependency[Target, A, B]", failed.getMessage());
        assertEquals("tree", failed.point());
        var boot = new LoadRig(true);
        boot.missingInBootstrap = List.of("C");
        failed = assertThrows(LoadFailure.class, () -> boot.activator().activate(boot.progress(), LoadRig.options(false), boot));
        assertEquals("failure.missing-dependency[Target, C]", failed.getMessage());
        assertFalse(boot.calls().contains("bootstrap"));
    }

    @Test
    void aPluginThatDisablesItselfHasFailed() {
        var rig = new LoadRig(false);
        rig.disablesItself = true;
        var failed = assertThrows(LoadFailure.class, () -> rig.activator().activate(rig.progress(), LoadRig.options(false), rig));
        assertEquals(Step.ENABLE, failed.step());
        assertTrue(failed.getMessage().contains("disabled itself"));
        assertFalse(rig.calls().contains("commands plugin true true"));
    }

    @Test
    void aPermissionThatExistsIsKeptAndReported() throws Exception {
        var rig = new LoadRig(false);
        var foreign = new Permission("target.own");
        rig.registered.put("target.own", foreign);
        rig.activator().activate(rig.progress(), LoadRig.options(false), rig);
        assertSame(foreign, rig.registered.get("target.own"));
        assertTrue(rig.warnings.getFirst().contains("target.own"), rig.warnings.toString());
    }

    @Test
    void onlyWhatAppearedSinceTheMarksIsNew() throws Exception {
        var rig = new LoadRig(false);
        var before = new Permission("other.before");
        rig.registered.put("other.before", before);
        var oldRecipe = new String("recipe");
        rig.recipes.add(oldRecipe);
        var progress = rig.progress();
        rig.activator().activate(progress, LoadRig.options(false), rig);
        var equalRecipe = new String("recipe");
        for (var i = 0; i < 2; i++) progress.newRecipes(rig.recipes);
        rig.recipes.add(equalRecipe);
        assertEquals(List.of(rig.own), progress.newPermissions(rig.registered.values()));
        assertEquals(1, progress.newRecipes(rig.recipes).size());
        assertSame(equalRecipe, progress.newRecipes(rig.recipes).getFirst(), "by identity, not by equals");
    }

    /** What other plugins register again after a data reload is new to the server, but not this plugin's. */
    @Test
    void aFailedLoadThatReloadedTheDataTakesNoRecipeBack() throws Exception {
        for (var how : List.of("table", "half", "neither", "enabled")) {
            var rig = new LoadRig(false);
            for (var i = 0; i < 10; i++) rig.recipes.add("old " + i);
            var progress = rig.progress();
            rig.activator().activate(progress, LoadRig.options(false), rig);
            var own = new String("own");
            switch (how) {
                case "table" -> rig.table = new Object();
                case "half" -> {
                    rig.recipes.clear();
                    for (var i = 0; i < 10; i++) rig.recipes.add(new String("old " + i));
                }
                case "enabled" -> rig.enabledOthers.add(FakePlugins.plugin("Nested"));
                default -> {
                }
            }
            rig.recipes.add(own);
            var windows = new EnableWindowListener(new EnableWindowListener.Source() {
                @Override
                public java.util.Collection<Permission> permissions() {
                    throw new AssertionError("a failed load has no window");
                }

                @Override
                public java.util.Collection<?> recipes() {
                    throw new AssertionError("a failed load has no window");
                }
            });
            var registrations = new Registrations(CleanSteps.Mode.FAILED_LOAD, windows, progress, rig);
            assertEquals(how.equals("neither") ? List.of(own) : List.of(), List.copyOf(registrations.recipes("Target")), how);
            assertEquals(how.equals("enabled") ? List.of() : List.of(rig.own), List.copyOf(registrations.permissions("Target")), how);
            assertEquals(!how.equals("neither"), registrations.mixed(), how + " is reported");
            assertFalse(new Registrations(CleanSteps.Mode.UNLOAD, windows, null, rig).mixed());
        }
    }

    @Test
    void aPluginThatRanGetsItsWindow() {
        var windows = new EnableWindowListener(new EnableWindowListener.Source() {
            @Override
            public java.util.Collection<Permission> permissions() {
                return List.of();
            }

            @Override
            public java.util.Collection<?> recipes() {
                return List.of();
            }
        });
        var registrations = new Registrations(CleanSteps.Mode.UNLOAD, windows, null, new LoadRig(false));
        assertEquals(List.of(), List.copyOf(registrations.permissions("Target")));
        assertEquals(List.of(), List.copyOf(registrations.recipes("Target")));
        assertFalse(registrations.mixed());
    }

    @Test
    void onlyTheNewInstanceGetsTheServerLoadEventAndItsFailureIsNotOurs() throws Exception {
        var rig = new LoadRig(false);
        var got = new ArrayList<String>();
        var listener = new Listener() {
        };
        rig.serverLoad.add(new RegisteredListener(listener, (l, e) -> got.add("other"), EventPriority.NORMAL, FakePlugins.plugin("Target"), false));
        rig.serverLoad.add(new RegisteredListener(listener, (l, e) -> {
            got.add("own");
            throw new NoClassDefFoundError("tp/X");
        }, EventPriority.NORMAL, rig.instance, false));
        rig.serverLoad.add(new RegisteredListener(listener, (l, e) -> got.add("own again"), EventPriority.NORMAL, rig.instance, false));
        rig.activator().activate(rig.progress(), LoadRig.options(false), rig);
        assertEquals(List.of("own", "own again"), got);
        assertEquals(1, rig.warnings.size(), rig.warnings.toString());
        assertTrue(rig.balanced());
        assertEquals("blockFlag", rig.calls().getLast());
    }

    @Test
    void bootstrapHandlersTellWhatIsNotApplied() throws Exception {
        var context = new LoadRig(true);
        var types = List.of(LifecycleEvents.COMMANDS, LifecycleEvents.DATAPACK_DISCOVERY, RegistryEvents.ENCHANTMENT.compose(), RegistryEvents.ENCHANTMENT.entryAdd());
        var id = new PluginId("Target");
        var open = new BootstrapFeatures(c -> types, Optional.empty());
        assertEquals(Map.of(Feature.DATAPACK, Support.NEEDS_DATA, Feature.REGISTRY, Support.FORCE_ONLY, Feature.REGISTRY_MODIFY, Support.REFUSED),
            supports(open.check(null, id, LoadRig.options(false))));
        assertEquals(Map.of(Feature.REGISTRY, Support.FORCE_ONLY, Feature.REGISTRY_MODIFY, Support.REFUSED),
            supports(open.check(null, id, LoadRig.options(true))));
        var gated = new BootstrapFeatures(c -> types, Optional.of((c, i, o) -> List.of(new FeatureFinding(i, Feature.REGISTRY, Support.WORKS, "gate"))));
        assertEquals(Map.of(Feature.REGISTRY, Support.WORKS), supports(gated.check(null, id, LoadRig.options(true))));
        var quiet = new BootstrapFeatures(c -> List.of(LifecycleEvents.COMMANDS), Optional.of((c, i, o) -> {
            throw new AssertionError("not asked without registry handlers");
        }));
        assertEquals(Map.of(), supports(quiet.check(context.context(), id, LoadRig.options(false))));
    }

    private static Map<Feature, Support> supports(List<FeatureFinding> findings) {
        var out = new TreeMap<Feature, Support>();
        for (var finding : findings) out.put(finding.feature(), finding.support());
        return out;
    }
}
